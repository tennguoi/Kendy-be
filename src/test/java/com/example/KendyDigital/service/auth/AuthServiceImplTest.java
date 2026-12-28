package com.example.KendyDigital.service.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EmptySource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;

import com.example.KendyDigital.common.ClientIpResolver;
import com.example.KendyDigital.dto.auth.request.AuthLoginRequest;
import com.example.KendyDigital.dto.auth.request.AuthRegisterRequest;
import com.example.KendyDigital.dto.auth.request.AuthTwoFactorEmailRequest;
import com.example.KendyDigital.dto.auth.response.AuthTokenResponse;
import com.example.KendyDigital.dto.auth.response.AuthUserResponse;
import com.example.KendyDigital.dto.auth.response.SecurityTokenResponse;
import com.example.KendyDigital.model.security.SecurityEventType;
import com.example.KendyDigital.model.security.SecuritySeverity;
import com.example.KendyDigital.model.user.UserAccount;
import com.example.KendyDigital.model.user.UserStatus;
import com.example.KendyDigital.repository.SystemSettingRepository;
import com.example.KendyDigital.repository.UserAccountRepository;
import com.example.KendyDigital.service.auth.impl.AuthServiceImpl;
import com.example.KendyDigital.service.security.TwoFactorService;
import com.example.KendyDigital.service.security.UserSecurityService;
import com.example.KendyDigital.service.security.monitor.SecuritySignal;
import com.example.KendyDigital.service.security.monitor.SecuritySignalService;
import com.example.KendyDigital.testsupport.builder.UserAccountBuilder;

/**
 * Unit test AuthServiceImpl — register / login / 2FA email code / logout.
 * <p>Ghi chú: forgot → verify → reset password nằm ở {@code UserSecurityServiceImpl},
 * không thuộc class này. Luồng mật khẩu của AuthService chỉ test BCrypt match và
 * dummy-hash chống timing.</p>
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("AuthServiceImpl — đăng ký, đăng nhập và 2FA")
class AuthServiceImplTest {

    private static final String RAW_PASSWORD = "Sup3rSecret!42";
    private static final String ENCODED_HASH = "$2a$10$encodedHashEncodedHashEncodedHashEncodedHashEncodedHash123456";

    @Mock
    private UserAccountRepository userAccountRepository;
    @Mock
    private PasswordEncoder passwordEncoder;
    @Mock
    private AuthTokenService authTokenService;
    @Mock
    private TwoFactorService twoFactorService;
    @Mock
    private UserSecurityService userSecurityService;
    @Mock
    private SystemSettingRepository systemSettingRepository;
    @Mock
    private SecuritySignalService securitySignalService;
    @Mock
    private ClientIpResolver clientIpResolver;

    @InjectMocks
    private AuthServiceImpl authService;

    private MockHttpServletResponse servletResponse;

    @BeforeEach
    void setUp() {
        servletResponse = new MockHttpServletResponse();
        Mockito.lenient().when(userAccountRepository.save(any()))
                .thenAnswer(invocation -> invocation.getArgument(0));
    }

    private static String uniqueEmail() {
        return "user-" + UUID.randomUUID() + "@test.local";
    }

    private SecuritySignal capturedSignal() {
        ArgumentCaptor<SecuritySignal> captor = ArgumentCaptor.forClass(SecuritySignal.class);
        verify(securitySignalService).record(captor.capture());
        return captor.getValue();
    }

    @Nested
    @DisplayName(" khi ĐĂNG KÝ ")
    class Register {

        @Test
        @DisplayName("tài khoản mới: email được chuẩn hoá, mật khẩu được mã hoá, lưu PENDING_VERIFY và gửi email xác minh")
        void registersNewUser_withNormalizedEmailAndEncodedPassword() {
            // given
            String email = uniqueEmail();
            given(userAccountRepository.findByEmailIgnoreCase(email)).willReturn(Optional.empty());
            given(passwordEncoder.encode(RAW_PASSWORD)).willReturn(ENCODED_HASH);

            // when
            AuthUserResponse response = authService.register(
                    new AuthRegisterRequest("Nguyễn Văn A", email.toUpperCase(), "0901234567", RAW_PASSWORD), "vi");

            // then — user được lưu đúng trạng thái
            ArgumentCaptor<UserAccount> captor = ArgumentCaptor.forClass(UserAccount.class);
            verify(userAccountRepository).save(captor.capture());
            UserAccount saved = captor.getValue();
            assertThat(saved.getEmail()).isEqualTo(email);
            assertThat(saved.getPasswordHash()).isEqualTo(ENCODED_HASH);
            assertThat(saved.getStatus()).isEqualTo(UserStatus.PENDING_VERIFY);
            assertThat(saved.getLocale()).isEqualTo("vi");
            assertThat(response.email()).isEqualTo(email);
            verify(userSecurityService).sendEmailVerification(saved);

            // side-effect có chủ đích: signal REGISTER_BURST
            assertThat(capturedSignal().type()).isEqualTo(SecurityEventType.REGISTER_BURST);
        }

        @Test
        @DisplayName("email đã tồn tại (đã xác minh) → CONFLICT, không lưu, không gửi mail")
        void rejectsDuplicateEmail_whenAlreadyVerified() {
            // given
            String email = uniqueEmail();
            UserAccount existing = UserAccountBuilder.aUser().withId(7L).withEmail(email)
                    .withStatus(UserStatus.ACTIVE).build();
            existing.verifyEmail();
            given(userAccountRepository.findByEmailIgnoreCase(email)).willReturn(Optional.of(existing));

            // when/then
            assertThatThrownBy(() -> authService.register(
                    new AuthRegisterRequest("Ai đó", email, null, RAW_PASSWORD), null))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
                    .hasMessageContaining("Email already exists");

            verify(userAccountRepository, never()).save(any());
            verify(userSecurityService, never()).sendEmailVerification(any());
        }

        @Test
        @DisplayName("email tồn tại nhưng CHƯA xác minh → cập nhật thông tin và gửi lại email xác minh, không lỗi")
        void updatesInfoAndResendsVerification_whenExistingEmailNotVerified() {
            // given
            String email = uniqueEmail();
            UserAccount existing = UserAccountBuilder.aUser().withId(7L).withEmail(email)
                    .withStatus(UserStatus.PENDING_VERIFY).build();
            given(userAccountRepository.findByEmailIgnoreCase(email)).willReturn(Optional.of(existing));
            given(passwordEncoder.encode(RAW_PASSWORD)).willReturn(ENCODED_HASH);

            // when
            AuthUserResponse response = authService.register(
                    new AuthRegisterRequest("Tên mới", email, "0901234567", RAW_PASSWORD), "en");

            // then — dùng lại user cũ, cập nhật thông tin
            assertThat(response.email()).isEqualTo(email);
            assertThat(existing.getName()).isEqualTo("Tên mới");
            assertThat(existing.getPasswordHash()).isEqualTo(ENCODED_HASH);
            assertThat(existing.getLocale()).isEqualTo("en");
            verify(userAccountRepository).save(existing);
            verify(userSecurityService).sendEmailVerification(existing);
            verify(securitySignalService, never()).record(any());
        }

        @Test
        @DisplayName("email tồn tại là tài khoản OAuth chưa có mật khẩu → CONFLICT kèm gợi ý provider")
        void rejectsDuplicateEmailWithProviderHint_whenExistingOAuthOnly() {
            // given
            String email = uniqueEmail();
            UserAccount existing = UserAccountBuilder.aUser().withId(7L).withEmail(email).build();
            existing.linkOAuth("google", "provider-id-1", null);
            given(userAccountRepository.findByEmailIgnoreCase(email)).willReturn(Optional.of(existing));

            // when/then
            assertThatThrownBy(() -> authService.register(
                    new AuthRegisterRequest("Ai đó", email, null, RAW_PASSWORD), null))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
                    .hasMessageContaining("Google");

            verify(userAccountRepository, never()).save(any());
        }

        @ParameterizedTest(name = "[{index}] phone = \"{0}\" → lưu null")
        @NullSource
        @EmptySource
        @ValueSource(strings = {"   "})
        @DisplayName("phone rỗng/blank → chuẩn hoá thành null")
        void storesNullPhone_whenPhoneIsBlank(String phone) {
            // given
            String email = uniqueEmail();
            given(userAccountRepository.findByEmailIgnoreCase(email)).willReturn(Optional.empty());
            given(passwordEncoder.encode(RAW_PASSWORD)).willReturn(ENCODED_HASH);

            // when
            authService.register(new AuthRegisterRequest("Nguyễn Văn B", email, phone, RAW_PASSWORD), null);

            // then
            ArgumentCaptor<UserAccount> captor = ArgumentCaptor.forClass(UserAccount.class);
            verify(userAccountRepository).save(captor.capture());
            assertThat(captor.getValue().getPhone()).isNull();
        }
    }

    @Nested
    @DisplayName(" khi ĐĂNG NHẬP ")
    class Login {

        @Test
        @DisplayName("mật khẩu khớp (BCrypt match) → phát hành token, reset bộ đếm sai, signal LOGIN_SUCCESS")
        void issuesToken_whenPasswordMatches() {
            // given
            String email = uniqueEmail();
            UserAccount user = UserAccountBuilder.aUser().withId(9L).withEmail(email)
                    .withPasswordHash(ENCODED_HASH).withStatus(UserStatus.ACTIVE).build();
            user.recordFailedLogin();
            user.recordFailedLogin();
            user.recordFailedLogin();
            given(userAccountRepository.findByEmailIgnoreCase(email)).willReturn(Optional.of(user));
            given(passwordEncoder.matches(RAW_PASSWORD, ENCODED_HASH)).willReturn(true);
            Instant expiresAt = Instant.now().plus(Duration.ofHours(12));
            given(authTokenService.issue(user, servletResponse))
                    .willReturn(new AuthTokenService.IssuedToken("token-abc", expiresAt));

            // when
            AuthTokenResponse response = authService.login(
                    new AuthLoginRequest(email, RAW_PASSWORD, null), "vi", servletResponse);

            // then
            verify(passwordEncoder).matches(RAW_PASSWORD, ENCODED_HASH);
            assertThat(response.accessToken()).isEqualTo("token-abc");
            assertThat(response.expiresAt()).isEqualTo(expiresAt);
            assertThat(response.user().email()).isEqualTo(email);
            assertThat(user.getFailedLoginAttempts()).isZero();
            verify(authTokenService).issue(user, servletResponse);
            assertThat(capturedSignal().type()).isEqualTo(SecurityEventType.LOGIN_SUCCESS);
        }

        @Test
        @DisplayName("sai mật khẩu → 401, tăng bộ đếm sai, signal LOGIN_FAILED, không phát hành token")
        void rejectsWrongPassword_andRecordsFailedLogin() {
            // given
            String email = uniqueEmail();
            UserAccount user = UserAccountBuilder.aUser().withId(9L).withEmail(email)
                    .withPasswordHash(ENCODED_HASH).withStatus(UserStatus.ACTIVE).build();
            given(userAccountRepository.findByEmailIgnoreCase(email)).willReturn(Optional.of(user));
            given(passwordEncoder.matches(RAW_PASSWORD, ENCODED_HASH)).willReturn(false);

            // when/then
            assertThatThrownBy(() -> authService.login(
                    new AuthLoginRequest(email, RAW_PASSWORD, null), null, servletResponse))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED))
                    .hasMessageContaining("Invalid credentials");

            assertThat(user.getFailedLoginAttempts()).isEqualTo(1);
            verify(userAccountRepository).save(user);
            verify(authTokenService, never()).issue(any(), any());
            assertThat(capturedSignal().type()).isEqualTo(SecurityEventType.LOGIN_FAILED);
        }

        @Test
        @DisplayName("sai mật khẩu đủ 5 lần → tài khoản bị khoá, lần thứ 5 signal ACCOUNT_LOCKED")
        void locksAccount_afterFiveFailedLogins() {
            // given
            String email = uniqueEmail();
            UserAccount user = UserAccountBuilder.aUser().withId(9L).withEmail(email)
                    .withPasswordHash(ENCODED_HASH).withStatus(UserStatus.ACTIVE).build();
            given(userAccountRepository.findByEmailIgnoreCase(email)).willReturn(Optional.of(user));
            given(passwordEncoder.matches(RAW_PASSWORD, ENCODED_HASH)).willReturn(false);

            // when — sai 5 lần
            for (int attempt = 0; attempt < 5; attempt++) {
                assertThatThrownBy(() -> authService.login(
                        new AuthLoginRequest(email, RAW_PASSWORD, null), null, servletResponse))
                        .isInstanceOf(ResponseStatusException.class);
            }

            // then — khoá sau 5 lần
            assertThat(user.isLocked()).isTrue();
            ArgumentCaptor<SecuritySignal> captor = ArgumentCaptor.forClass(SecuritySignal.class);
            verify(securitySignalService, times(5)).record(captor.capture());
            List<SecuritySignal> signals = captor.getAllValues();
            assertThat(signals.get(3).type()).isEqualTo(SecurityEventType.LOGIN_FAILED);
            assertThat(signals.get(4).type()).isEqualTo(SecurityEventType.ACCOUNT_LOCKED);
            assertThat(signals.get(4).severity()).isEqualTo(SecuritySeverity.MEDIUM);
        }

        @Test
        @DisplayName("email không tồn tại → vẫn chạy bcrypt trên dummy hash (chống timing) rồi 401")
        void runsBcryptOnDummyHash_whenEmailUnknown() {
            // given
            String email = uniqueEmail();
            given(userAccountRepository.findByEmailIgnoreCase(email)).willReturn(Optional.empty());

            // when/then
            assertThatThrownBy(() -> authService.login(
                    new AuthLoginRequest(email, RAW_PASSWORD, null), null, servletResponse))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED))
                    .hasMessageContaining("Invalid credentials");

            // dummy hash định dạng BCrypt ($2a$10$…, 60 ký tự) — KHÔNG phải hash thật của user
            verify(passwordEncoder).matches(eq(RAW_PASSWORD),
                    argThat(hash -> hash.startsWith("$2a$10$") && hash.length() == 60));
            verify(userAccountRepository, never()).save(any());
            verify(authTokenService, never()).issue(any(), any());
            SecuritySignal signal = capturedSignal();
            assertThat(signal.type()).isEqualTo(SecurityEventType.LOGIN_UNKNOWN_EMAIL);
            assertThat(signal.severity()).isEqualTo(SecuritySeverity.LOW);
        }

        @Test
        @DisplayName("user bị khoá tạm thời (lockedUntil tương lai) → 401 thông báo chung, không so mật khẩu")
        void rejectsLockedUser_withoutCheckingPassword() {
            // given
            String email = uniqueEmail();
            UserAccount user = UserAccountBuilder.aUser().withId(9L).withEmail(email)
                    .withPasswordHash(ENCODED_HASH).withStatus(UserStatus.ACTIVE).build();
            user.setLockedUntil(Instant.now().plus(Duration.ofMinutes(15)));
            given(userAccountRepository.findByEmailIgnoreCase(email)).willReturn(Optional.of(user));

            // when/then — khoá tạm thời bị che bằng thông báo "Invalid credentials" (401), tránh lộ trạng thái
            assertThatThrownBy(() -> authService.login(
                    new AuthLoginRequest(email, RAW_PASSWORD, null), null, servletResponse))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED))
                    .hasMessageContaining("Invalid credentials");

            verify(passwordEncoder, never()).matches(anyString(), anyString());
            verify(authTokenService, never()).issue(any(), any());
        }

        @Test
        @DisplayName("user có status LOCKED → 403 Account is not active dù mật khẩu đúng")
        void returnsForbidden_whenUserStatusLocked() {
            // given
            String email = uniqueEmail();
            UserAccount user = UserAccountBuilder.aUser().withId(9L).withEmail(email)
                    .withPasswordHash(ENCODED_HASH).withStatus(UserStatus.LOCKED).build();
            given(userAccountRepository.findByEmailIgnoreCase(email)).willReturn(Optional.of(user));
            given(passwordEncoder.matches(RAW_PASSWORD, ENCODED_HASH)).willReturn(true);

            // when/then
            assertThatThrownBy(() -> authService.login(
                    new AuthLoginRequest(email, RAW_PASSWORD, null), null, servletResponse))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN))
                    .hasMessageContaining("Account is not active");

            verify(authTokenService, never()).issue(any(), any());
        }

        @Test
        @DisplayName("user INACTIVE → 403 Account is not active dù mật khẩu đúng")
        void returnsForbidden_whenUserInactive() {
            // given
            String email = uniqueEmail();
            UserAccount user = UserAccountBuilder.aUser().withId(9L).withEmail(email)
                    .withPasswordHash(ENCODED_HASH).locked().build();
            given(userAccountRepository.findByEmailIgnoreCase(email)).willReturn(Optional.of(user));
            given(passwordEncoder.matches(RAW_PASSWORD, ENCODED_HASH)).willReturn(true);

            // when/then
            assertThatThrownBy(() -> authService.login(
                    new AuthLoginRequest(email, RAW_PASSWORD, null), null, servletResponse))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN))
                    .hasMessageContaining("Account is not active");

            verify(userSecurityService, never()).sendEmailVerification(any());
            verify(authTokenService, never()).issue(any(), any());
        }

        @Test
        @DisplayName("user PENDING_VERIFY → 403 EMAIL_NOT_VERIFIED và gửi lại email xác minh")
        void returnsEmailNotVerified_whenPendingVerify() {
            // given
            String email = uniqueEmail();
            UserAccount user = UserAccountBuilder.aUser().withId(9L).withEmail(email)
                    .withPasswordHash(ENCODED_HASH).withStatus(UserStatus.PENDING_VERIFY).build();
            given(userAccountRepository.findByEmailIgnoreCase(email)).willReturn(Optional.of(user));
            given(passwordEncoder.matches(RAW_PASSWORD, ENCODED_HASH)).willReturn(true);

            // when/then
            assertThatThrownBy(() -> authService.login(
                    new AuthLoginRequest(email, RAW_PASSWORD, null), null, servletResponse))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN))
                    .hasMessageContaining("EMAIL_NOT_VERIFIED");

            verify(userSecurityService).sendEmailVerification(user);
            verify(authTokenService, never()).issue(any(), any());
        }

        @ParameterizedTest(name = "[{index}] twoFactorCode = \"{0}\"")
        @NullSource
        @EmptySource
        @ValueSource(strings = {" ", "\t"})
        @DisplayName("2FA bật mà thiếu/blank mã → 403 yêu cầu 2FA và gửi mã qua email")
        void requiresTwoFactorCode_whenTwoFactorEnabled(String blankCode) {
            // given
            String email = uniqueEmail();
            UserAccount user = UserAccountBuilder.aUser().withId(9L).withEmail(email)
                    .withPasswordHash(ENCODED_HASH).withStatus(UserStatus.ACTIVE)
                    .withTwoFactor("JBSWY3DPEHPK3PXP").build();
            given(userAccountRepository.findByEmailIgnoreCase(email)).willReturn(Optional.of(user));
            given(passwordEncoder.matches(RAW_PASSWORD, ENCODED_HASH)).willReturn(true);

            // when/then
            assertThatThrownBy(() -> authService.login(
                    new AuthLoginRequest(email, RAW_PASSWORD, blankCode), null, servletResponse))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN))
                    .hasMessageContaining("2FA code required");

            verify(userSecurityService).sendTwoFactorEmailCode(user);
            verify(authTokenService, never()).issue(any(), any());
        }

        @Test
        @DisplayName("2FA bật + mã TOTP đúng → phát hành token")
        void issuesToken_whenTwoFactorTotpCodeValid() {
            // given
            String email = uniqueEmail();
            String secret = "JBSWY3DPEHPK3PXP";
            UserAccount user = UserAccountBuilder.aUser().withId(9L).withEmail(email)
                    .withPasswordHash(ENCODED_HASH).withStatus(UserStatus.ACTIVE).withTwoFactor(secret).build();
            given(userAccountRepository.findByEmailIgnoreCase(email)).willReturn(Optional.of(user));
            given(passwordEncoder.matches(RAW_PASSWORD, ENCODED_HASH)).willReturn(true);
            given(twoFactorService.verify(secret, "123456")).willReturn(true);
            given(authTokenService.issue(user, servletResponse))
                    .willReturn(new AuthTokenService.IssuedToken("token-2fa", Instant.now().plusSeconds(3600)));

            // when
            AuthTokenResponse response = authService.login(
                    new AuthLoginRequest(email, RAW_PASSWORD, "123456"), null, servletResponse);

            // then
            verify(twoFactorService).verify(secret, "123456");
            assertThat(response.accessToken()).isEqualTo("token-2fa");
            verify(userAccountRepository).save(user);
            assertThat(capturedSignal().type()).isEqualTo(SecurityEventType.LOGIN_SUCCESS);
        }

        @Test
        @DisplayName("2FA bật + backup code hợp lệ → mã bị xoá khỏi danh sách (dùng 1 lần) rồi phát hành token")
        void consumesBackupCode_once_whenTotpInvalid() {
            // given
            String email = uniqueEmail();
            UserAccount user = UserAccountBuilder.aUser().withId(9L).withEmail(email)
                    .withPasswordHash(ENCODED_HASH).withStatus(UserStatus.ACTIVE)
                    .withTwoFactor("JBSWY3DPEHPK3PXP").build();
            user.setBackupCodes("ENC-1\nENC-2\nENC-3");
            given(userAccountRepository.findByEmailIgnoreCase(email)).willReturn(Optional.of(user));
            given(passwordEncoder.matches(RAW_PASSWORD, ENCODED_HASH)).willReturn(true);
            given(twoFactorService.verify("JBSWY3DPEHPK3PXP", "BBBBB-22222")).willReturn(false);
            given(userSecurityService.verifyEmailTwoFactorCode(user, "BBBBB-22222")).willReturn(false);
            given(twoFactorService.verifyBackupCode("ENC-1\nENC-2\nENC-3", "BBBBB-22222")).willReturn(true);
            given(twoFactorService.removeUsedBackupCode("ENC-1\nENC-2\nENC-3", "BBBBB-22222"))
                    .willReturn("ENC-1\nENC-3");
            given(authTokenService.issue(user, servletResponse))
                    .willReturn(new AuthTokenService.IssuedToken("token-backup", Instant.now().plusSeconds(3600)));

            // when
            AuthTokenResponse response = authService.login(
                    new AuthLoginRequest(email, RAW_PASSWORD, "BBBBB-22222"), null, servletResponse);

            // then — backup code đã bị loại khỏi danh sách trước khi lưu
            assertThat(response.accessToken()).isEqualTo("token-backup");
            assertThat(user.getBackupCodes()).isEqualTo("ENC-1\nENC-3");
            verify(userAccountRepository, times(2)).save(user);
        }

        @Test
        @DisplayName("2FA bật + mã sai hết (TOTP, email, backup) → 401, tăng bộ đếm 2FA, signal TWO_FACTOR_FAILED")
        void rejectsWrongTwoFactorCode_andRecordsFailedTwoFactor() {
            // given
            String email = uniqueEmail();
            String secret = "JBSWY3DPEHPK3PXP";
            UserAccount user = UserAccountBuilder.aUser().withId(9L).withEmail(email)
                    .withPasswordHash(ENCODED_HASH).withStatus(UserStatus.ACTIVE).withTwoFactor(secret).build();
            given(userAccountRepository.findByEmailIgnoreCase(email)).willReturn(Optional.of(user));
            given(passwordEncoder.matches(RAW_PASSWORD, ENCODED_HASH)).willReturn(true);
            given(twoFactorService.verify(secret, "000000")).willReturn(false);
            given(userSecurityService.verifyEmailTwoFactorCode(user, "000000")).willReturn(false);
            given(twoFactorService.verifyBackupCode(null, "000000")).willReturn(false);

            // when/then — thông báo chung, không xác nhận mật khẩu đã đúng
            assertThatThrownBy(() -> authService.login(
                    new AuthLoginRequest(email, RAW_PASSWORD, "000000"), null, servletResponse))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED))
                    .hasMessageContaining("Invalid credentials");

            assertThat(user.getFailedTwoFactorAttempts()).isEqualTo(1);
            verify(userAccountRepository).save(user);
            verify(authTokenService, never()).issue(any(), any());
            SecuritySignal signal = capturedSignal();
            assertThat(signal.type()).isEqualTo(SecurityEventType.TWO_FACTOR_FAILED);
            assertThat(signal.severity()).isEqualTo(SecuritySeverity.MEDIUM);
        }

        @Test
        @DisplayName("2FA bị khoá do sai mã quá nhiều → 401 ngay, không kiểm tra mã nữa")
        void rejectsLogin_withoutVerifyingCode_whenTwoFactorLocked() {
            // given
            String email = uniqueEmail();
            UserAccount user = UserAccountBuilder.aUser().withId(9L).withEmail(email)
                    .withPasswordHash(ENCODED_HASH).withStatus(UserStatus.ACTIVE)
                    .withTwoFactor("JBSWY3DPEHPK3PXP").build();
            for (int attempt = 0; attempt < 5; attempt++) {
                user.recordFailedTwoFactor();
            }
            given(userAccountRepository.findByEmailIgnoreCase(email)).willReturn(Optional.of(user));
            given(passwordEncoder.matches(RAW_PASSWORD, ENCODED_HASH)).willReturn(true);

            // when/then
            assertThat(user.isTwoFactorLocked()).isTrue();
            assertThatThrownBy(() -> authService.login(
                    new AuthLoginRequest(email, RAW_PASSWORD, "123456"), null, servletResponse))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED))
                    .hasMessageContaining("Invalid credentials");

            verify(twoFactorService, never()).verify(anyString(), anyString());
            verify(userSecurityService, never()).verifyEmailTwoFactorCode(any(), anyString());
            verify(twoFactorService, never()).verifyBackupCode(anyString(), anyString());
            verify(authTokenService, never()).issue(any(), any());
        }
    }

    @Nested
    @DisplayName(" khi xin MÃ 2FA QUA EMAIL (bước 1) ")
    class SendLoginTwoFactorEmailCode {

        @Test
        @DisplayName("đúng mật khẩu + 2FA bật → trả về kết quả gửi mã từ UserSecurityService")
        void sendsTwoFactorEmailCode_whenPasswordValid() {
            // given
            String email = uniqueEmail();
            UserAccount user = UserAccountBuilder.aUser().withId(9L).withEmail(email)
                    .withPasswordHash(ENCODED_HASH).withStatus(UserStatus.ACTIVE)
                    .withTwoFactor("JBSWY3DPEHPK3PXP").build();
            given(userAccountRepository.findByEmailIgnoreCase(email)).willReturn(Optional.of(user));
            given(passwordEncoder.matches(RAW_PASSWORD, ENCODED_HASH)).willReturn(true);
            SecurityTokenResponse expected = new SecurityTokenResponse(
                    "Mã đã được gửi", Instant.now().plusSeconds(300), "email-code-token");
            given(userSecurityService.sendTwoFactorEmailCode(user)).willReturn(expected);

            // when
            SecurityTokenResponse actual = authService.sendLoginTwoFactorEmailCode(
                    new AuthTwoFactorEmailRequest(email, RAW_PASSWORD));

            // then
            assertThat(actual).isSameAs(expected);
        }

        @Test
        @DisplayName("2FA chưa bật → 409 CONFLICT, không gửi mã")
        void returnsConflict_whenTwoFactorNotEnabled() {
            // given
            String email = uniqueEmail();
            UserAccount user = UserAccountBuilder.aUser().withId(9L).withEmail(email)
                    .withPasswordHash(ENCODED_HASH).withStatus(UserStatus.ACTIVE).build();
            given(userAccountRepository.findByEmailIgnoreCase(email)).willReturn(Optional.of(user));
            given(passwordEncoder.matches(RAW_PASSWORD, ENCODED_HASH)).willReturn(true);

            // when/then
            assertThatThrownBy(() -> authService.sendLoginTwoFactorEmailCode(
                    new AuthTwoFactorEmailRequest(email, RAW_PASSWORD)))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
                    .hasMessageContaining("2FA is not enabled");

            verify(userSecurityService, never()).sendTwoFactorEmailCode(any());
        }

        @Test
        @DisplayName("sai mật khẩu → 401, tăng bộ đếm sai, không gửi mã")
        void returnsUnauthorized_whenPasswordWrong() {
            // given
            String email = uniqueEmail();
            UserAccount user = UserAccountBuilder.aUser().withId(9L).withEmail(email)
                    .withPasswordHash(ENCODED_HASH).withStatus(UserStatus.ACTIVE)
                    .withTwoFactor("JBSWY3DPEHPK3PXP").build();
            given(userAccountRepository.findByEmailIgnoreCase(email)).willReturn(Optional.of(user));
            given(passwordEncoder.matches(RAW_PASSWORD, ENCODED_HASH)).willReturn(false);

            // when/then
            assertThatThrownBy(() -> authService.sendLoginTwoFactorEmailCode(
                    new AuthTwoFactorEmailRequest(email, RAW_PASSWORD)))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED))
                    .hasMessageContaining("Invalid credentials");

            assertThat(user.getFailedLoginAttempts()).isEqualTo(1);
            verify(userAccountRepository).save(user);
            verify(userSecurityService, never()).sendTwoFactorEmailCode(any());
        }

        @Test
        @DisplayName("email không tồn tại → 401 thông báo chung (không tiết lộ email)")
        void returnsUnauthorized_whenEmailUnknown() {
            // given
            String email = uniqueEmail();
            given(userAccountRepository.findByEmailIgnoreCase(email)).willReturn(Optional.empty());

            // when/then
            assertThatThrownBy(() -> authService.sendLoginTwoFactorEmailCode(
                    new AuthTwoFactorEmailRequest(email, RAW_PASSWORD)))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED))
                    .hasMessageContaining("Invalid credentials");

            verify(passwordEncoder, never()).matches(anyString(), anyString());
            verify(userSecurityService, never()).sendTwoFactorEmailCode(any());
        }
    }

    @Nested
    @DisplayName(" khi ĐĂNG XUẤT ")
    class Logout {

        @Test
        @DisplayName("logout → thu hồi phiên qua AuthTokenService với đúng token")
        void revokesSession_onLogout() {
            // when
            authService.logout("raw-token", servletResponse);

            // then
            verify(authTokenService).revoke("raw-token", servletResponse);
        }
    }
}
