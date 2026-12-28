package com.example.KendyDigital.service.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import com.example.KendyDigital.model.user.UserAccount;
import com.example.KendyDigital.service.security.impl.TwoFactorServiceImpl;
import com.example.KendyDigital.service.security.qrcode.QrCodeService;
import com.example.KendyDigital.testsupport.builder.UserAccountBuilder;

/**
 * Unit test TwoFactorServiceImpl — TOTP + backup codes.
 * <p>Mã TOTP mong đợi được tính lại theo RFC 6238 (HmacSHA1, 6 chữ số, cửa sổ 30s,
 * dung sai ±1 window) đúng với thuật toán trong service.</p>
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("TwoFactorServiceImpl — TOTP và backup codes")
class TwoFactorServiceImplTest {

    private static final String SECRET = "JBSWY3DPEHPK3PXP";
    private static final String BASE32_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

    @Mock
    private PasswordEncoder passwordEncoder;
    @Mock
    private QrCodeService qrCodeService;

    @InjectMocks
    private TwoFactorServiceImpl twoFactorService;

    private static String uniqueEmail() {
        return "user-" + UUID.randomUUID() + "@test.local";
    }

    // ---------- helper: tính lại TOTP theo đúng thuật toán của service ----------

    private static byte[] base32Decode(String secret) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int buffer = 0;
        int bits = 0;
        for (char c : secret.toCharArray()) {
            int value = BASE32_ALPHABET.indexOf(c);
            if (value < 0) {
                continue;
            }
            buffer = (buffer << 5) | value;
            bits += 5;
            if (bits >= 8) {
                out.write((buffer >> (bits - 8)) & 0xFF);
                bits -= 8;
            }
        }
        return out.toByteArray();
    }

    private static long currentTimeWindow() {
        return System.currentTimeMillis() / 1000 / 30;
    }

    private static String totpAt(String base32Secret, long timeWindow) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(base32Decode(base32Secret), "HmacSHA1"));
            byte[] counter = ByteBuffer.allocate(8).putLong(timeWindow).array();
            byte[] hash = mac.doFinal(counter);
            int offset = hash[hash.length - 1] & 0xF;
            int binary = ((hash[offset] & 0x7F) << 24) | ((hash[offset + 1] & 0xFF) << 16)
                    | ((hash[offset + 2] & 0xFF) << 8) | (hash[offset + 3] & 0xFF);
            return "%06d".formatted(binary % 1_000_000);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException(exception);
        }
    }

    /** Các mã TOTP trong phạm vi verify() chấp nhận (window hiện tại ±1, +1 window dự phòng chống race). */
    private static Set<String> codesAcceptableByVerify(String secret) {
        long window = currentTimeWindow();
        Set<String> codes = new HashSet<>();
        for (long offset = -1; offset <= 2; offset++) {
            codes.add(totpAt(secret, window + offset));
        }
        return codes;
    }

    /** Bump một mã 6 chữ số tới khi chắc chắn nằm ngoài tập hợp mã hợp lệ (không phụ thuộc may rủi). */
    private static String codeOutside(Set<String> validCodes, String candidate) {
        while (validCodes.contains(candidate)) {
            candidate = "%06d".formatted((Integer.parseInt(candidate) + 1) % 1_000_000);
        }
        return candidate;
    }

    @Nested
    @DisplayName(" khi XÁC MINH mã TOTP ")
    class VerifyTotp {

        @Test
        @DisplayName("mã TOTP đúng tại window hiện tại → true")
        void acceptsCurrentTotpCode() {
            // given — mã sinh cho window hiện tại
            String code = totpAt(SECRET, currentTimeWindow());

            // when/then
            assertThat(twoFactorService.verify(SECRET, code)).isTrue();
        }

        @Test
        @DisplayName("mã TOTP của window trước (clock drift 1 bước 30s) → true (dung sai ±1 window)")
        void acceptsPreviousWindowTotpCode() {
            // given — người dùng gõ mã vừa hết hạn, vẫn nằm trong cửa sổ dung sai
            String code = totpAt(SECRET, currentTimeWindow() - 1);

            // when/then
            assertThat(twoFactorService.verify(SECRET, code)).isTrue();
        }

        @Test
        @DisplayName("mã TOTP sai → false")
        void rejectsWrongTotpCode() {
            // given — mã 6 chữ số chắc chắn khác mọi mã trong cửa sổ được chấp nhận
            String wrong = codeOutside(codesAcceptableByVerify(SECRET), "000000");

            // when/then
            assertThat(twoFactorService.verify(SECRET, wrong)).isFalse();
        }

        @Test
        @DisplayName("mã TOTP hết hạn (10 window ≈ 5 phút trước) → false")
        void rejectsExpiredTotpCode() {
            // given
            String expired = codeOutside(codesAcceptableByVerify(SECRET),
                    totpAt(SECRET, currentTimeWindow() - 10));

            // when/then
            assertThat(twoFactorService.verify(SECRET, expired)).isFalse();
        }

        @Test
        @DisplayName("secret null → false ngay cả khi mã trông hợp lệ")
        void rejectsNullSecret() {
            // given
            String code = totpAt(SECRET, currentTimeWindow());

            // when/then
            assertThat(twoFactorService.verify(null, code)).isFalse();
        }

        @ParameterizedTest(name = "[{index}] code = \"{0}\" → false")
        @NullSource
        @ValueSource(strings = {"", "  ", "abcdef", "12ab56", "1234567"})
        @DisplayName("mã sai định dạng (null/rỗng/ký tự/7 chữ số) → false")
        void rejectsInvalidCodeFormats(String code) {
            // when/then
            assertThat(twoFactorService.verify(SECRET, code)).isFalse();
        }
    }

    @Nested
    @DisplayName(" khi SINH secret và backup codes ")
    class GenerateSecretAndBackupCodes {

        @Test
        @DisplayName("sinh secret Base32 20 ký tự (A-Z, 2-7), mỗi lần sinh là duy nhất")
        void generatesUniqueBase32Secrets() {
            // when
            String secret = twoFactorService.generateSecret();

            // then
            assertThat(secret).hasSize(20).matches("[A-Z2-7]{20}");
            Set<String> secrets = new HashSet<>();
            for (int i = 0; i < 10; i++) {
                secrets.add(twoFactorService.generateSecret());
            }
            assertThat(secrets).hasSize(10);
        }

        @Test
        @DisplayName("sinh 8 backup codes định dạng XXXXX-XXXXX, không trùng nhau")
        void generatesEightDistinctBackupCodes() {
            // when
            List<String> codes = twoFactorService.generateBackupCodes();

            // then
            assertThat(codes).hasSize(8).doesNotHaveDuplicates();
            assertThat(codes).allMatch(code -> code.matches("[A-Z0-9]{5}-[A-Z0-9]{5}"));
        }
    }

    @Nested
    @DisplayName(" khi LƯU TRỮ và XÁC MINH backup codes ")
    class StoredBackupCodes {

        @Test
        @DisplayName("hashStoredBackupCodes: mã hoá từng mã rồi nối bằng dấu xuống dòng")
        void hashesEachBackupCodeJoinedByNewline() {
            // given
            given(passwordEncoder.encode("AAAAA-11111")).willReturn("ENC-1");
            given(passwordEncoder.encode("BBBBB-22222")).willReturn("ENC-2");

            // when
            String stored = twoFactorService.hashStoredBackupCodes(List.of("AAAAA-11111", "BBBBB-22222"));

            // then
            assertThat(stored).isEqualTo("ENC-1\nENC-2");
        }

        @Test
        @DisplayName("verifyBackupCode: mã khớp → true và quét hết danh sách (chống timing attack)")
        void matchesBackupCode_andScansAllCodesForConstantTime() {
            // given
            given(passwordEncoder.matches("BBBBB-22222", "ENC-1")).willReturn(false);
            given(passwordEncoder.matches("BBBBB-22222", "ENC-2")).willReturn(true);
            given(passwordEncoder.matches("BBBBB-22222", "ENC-3")).willReturn(false);

            // when
            boolean matched = twoFactorService.verifyBackupCode("ENC-1\nENC-2\nENC-3", "BBBBB-22222");

            // then — không dừng sớm khi tìm thấy, quét đủ cả 3 mã
            assertThat(matched).isTrue();
            verify(passwordEncoder, times(3)).matches(eq("BBBBB-22222"), anyString());
        }

        @Test
        @DisplayName("verifyBackupCode: mã không khớp mã nào → false")
        void rejectsUnknownBackupCode() {
            // given
            given(passwordEncoder.matches(anyString(), anyString())).willReturn(false);

            // when/then
            assertThat(twoFactorService.verifyBackupCode("ENC-1\nENC-2", "ZZZZZ-99999")).isFalse();
        }

        @Test
        @DisplayName("verifyBackupCode: danh sách rỗng → vẫn chạy dummy check chống timing và trả false")
        void runsDummyCheck_whenNoStoredCodes() {
            // when
            boolean matched = twoFactorService.verifyBackupCode("   ", "BBBBB-22222");

            // then — dummy hash vẫn được so để giữ thời gian phản hồi ổn định
            assertThat(matched).isFalse();
            verify(passwordEncoder).matches(eq("BBBBB-22222"), argThat(dummy -> dummy.contains("dummy")));
        }

        @Test
        @DisplayName("verifyBackupCode: stored hoặc code null → false, không đụng encoder")
        void returnsFalse_whenBackupCodeInputsNull() {
            // when/then
            assertThat(twoFactorService.verifyBackupCode(null, "BBBBB-22222")).isFalse();
            assertThat(twoFactorService.verifyBackupCode("ENC-1", null)).isFalse();

            verifyNoInteractions(passwordEncoder);
        }

        @Test
        @DisplayName("removeUsedBackupCode: xoá đúng mã đã dùng, giữ lại phần còn lại nối bằng \\n")
        void removesOnlyTheUsedBackupCode() {
            // given
            given(passwordEncoder.matches("BBBBB-22222", "ENC-1")).willReturn(false);
            given(passwordEncoder.matches("BBBBB-22222", "ENC-2")).willReturn(true);
            given(passwordEncoder.matches("BBBBB-22222", "ENC-3")).willReturn(false);

            // when
            String remaining = twoFactorService.removeUsedBackupCode("ENC-1\nENC-2\nENC-3", "BBBBB-22222");

            // then
            assertThat(remaining).isEqualTo("ENC-1\nENC-3");
        }
    }

    @Nested
    @DisplayName(" khi sinh MÃ QR cho authenticator ")
    class QrCode {

        @Test
        @DisplayName("generateQRCode: ủy quyền cho QrCodeService với đúng secret/email/issuer")
        void delegatesQrCodePngGeneration() {
            // given
            byte[] png = new byte[] {1, 2, 3};
            String email = uniqueEmail();
            given(qrCodeService.generateTotpQrCodePng(SECRET, email, "KendyDigital")).willReturn(png);

            // when
            byte[] result = twoFactorService.generateQRCode(SECRET, email, "KendyDigital");

            // then
            assertThat(result).isSameAs(png);
            verify(qrCodeService).generateTotpQrCodePng(SECRET, email, "KendyDigital");
        }

        @Test
        @DisplayName("qrCodeBase64: ủy quyền cho QrCodeService với đúng secret/email/issuer")
        void delegatesQrCodeBase64Generation() {
            // given
            String email = uniqueEmail();
            given(qrCodeService.generateTotpQrCodeBase64(SECRET, email, "KendyDigital"))
                    .willReturn("data:image/png;base64,AAAA");

            // when
            String result = twoFactorService.qrCodeBase64(SECRET, email, "KendyDigital");

            // then
            assertThat(result).isEqualTo("data:image/png;base64,AAAA");
            verify(qrCodeService).generateTotpQrCodeBase64(SECRET, email, "KendyDigital");
        }
    }

    @Nested
    @DisplayName(" trạng thái 2FA trên UserAccount (enable / disable / reset) ")
    class UserAccountTwoFactorState {

        @Test
        @DisplayName("enableTwoFactor: bật cờ, lưu secret và backup codes")
        void enableStoresSecretAndBackupCodes() {
            // given
            UserAccount user = UserAccountBuilder.aUser().build();

            // when
            user.enableTwoFactor(SECRET, "ENC-1\nENC-2");

            // then
            assertThat(user.isTwoFactorEnabled()).isTrue();
            assertThat(user.getTwoFactorSecret()).isEqualTo(SECRET);
            assertThat(user.getBackupCodes()).isEqualTo("ENC-1\nENC-2");
        }

        @Test
        @DisplayName("disableTwoFactor: tắt cờ, xoá secret và backup codes")
        void disableClearsSecretAndBackupCodes() {
            // given
            UserAccount user = UserAccountBuilder.aUser().withTwoFactor(SECRET).build();
            user.setBackupCodes("ENC-1\nENC-2");

            // when
            user.disableTwoFactor();

            // then
            assertThat(user.isTwoFactorEnabled()).isFalse();
            assertThat(user.getTwoFactorSecret()).isNull();
            assertThat(user.getBackupCodes()).isNull();
        }

        @Test
        @DisplayName("resetTwoFactor: xoá sạch cấu hình 2FA như disable")
        void resetClearsConfigurationLikeDisable() {
            // given
            UserAccount user = UserAccountBuilder.aUser().withTwoFactor(SECRET).build();
            user.setBackupCodes("ENC-1\nENC-2");

            // when
            user.resetTwoFactor();

            // then
            assertThat(user.isTwoFactorEnabled()).isFalse();
            assertThat(user.getTwoFactorSecret()).isNull();
            assertThat(user.getBackupCodes()).isNull();
        }
    }
}
