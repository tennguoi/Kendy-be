package com.example.KendyDigital.service.bank;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.junit.jupiter.MockitoExtension;

import com.example.KendyDigital.config.BankProperties;

/**
 * Unit test hàm thuần tách depositCode khỏi nội dung chuyển khoản.
 * <p>Đầu vào là chuỗi tự do từ ngân hàng (SePay): có thể có nhiễu ký tự,
 * viết thường, hoặc thiếu mã hoàn toàn. Không có gì để mock — dùng đối tượng thật.</p>
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("DepositCodeExtractor — tách depositCode từ nội dung chuyển khoản")
class DepositCodeExtractorTest {

    private static final String PREFIX = "KD";

    private DepositCodeExtractor extractor;

    @BeforeEach
    void setUp() {
        extractor = new DepositCodeExtractor(bankProperties());
    }

    private static BankProperties bankProperties() {
        BankProperties properties = new BankProperties();
        properties.setTransferPrefix(PREFIX);
        return properties;
    }

    @Nested
    @DisplayName(" khi nội dung có code chuẩn ")
    class ParseStandardFormat {

        @ParameterizedTest(name = "[{index}] \"{0}\" → {1}")
        @CsvSource({
                "KDAB12345678, KDAB12345678",
                "NAP TIEN KDAB12345678, KDAB12345678",
                "chuyen tien kdab12345678 vao tk, KDAB12345678",
                "CK 27/11 KDAB12345678 VND 100000, KDAB12345678",
                "(KDAB12345678), KDAB12345678",
                "KD12345678, KD12345678"
        })
        @DisplayName("tách đúng code từ format chuẩn (kể cả chữ thường, dấu câu, đứng giữa câu)")
        void extractsStandardFormat(String content, String expected) {
            // when
            Optional<String> extracted = extractor.extractDepositCode(content, null);

            // then
            assertThat(extracted).contains(expected);
        }

        @Test
        @DisplayName("code viết thường ở giữa câu → chuẩn hoá thành IN HOA")
        void normalizesExtractedCode_toUpperCase() {
            // when
            Optional<String> extracted = extractor.extractDepositCode(
                    "vui long nap theo noi dung kdab12345678 de duoc cong tien", null);

            // then
            assertThat(extracted).contains("KDAB12345678");
        }

        @ParameterizedTest(name = "[{index}] \"{0}\" → không nhận")
        @ValueSource(strings = {"KD1234567", "KDX", "KD"})
        @DisplayName("code quá ngắn (< 8 ký tự sau tiền tố) → không nhận")
        void rejectsTooShortCode(String content) {
            // when/then
            assertThat(extractor.extractDepositCode(content, null)).isEmpty();
        }

        @ParameterizedTest(name = "[{index}] \"{0}\" → không nhận")
        @ValueSource(strings = {"XKDAB12345678", "makhachhangXKDAB12345678"})
        @DisplayName("tiền tố dính liền ký tự chữ/số phía trước (mất word boundary) → không nhận")
        void rejectsCode_gluedToPrecedingWord(String content) {
            // when/then
            assertThat(extractor.extractDepositCode(content, null)).isEmpty();
        }
    }

    @Nested
    @DisplayName(" khi nội dung có nhiễu ký tự quanh code ")
    class NoiseAroundCode {

        @Test
        @DisplayName("nhiễu dày đặc (số tài khoản, ký tự đặc biệt, mã tham chiếu) → vẫn tách đúng code")
        void extractsCode_surroundedByNoise() {
            // given
            String content = "NGAN HANG ACB | TK 970422888888 | ND: nap tien "
                    + PREFIX + "AB12345678 | ref FT22110099";

            // when
            Optional<String> extracted = extractor.extractDepositCode(content, null);

            // then
            assertThat(extracted).contains(PREFIX + "AB12345678");
        }

        @Test
        @DisplayName("nhiều code trong nội dung → danh sách theo thứ tự xuất hiện, lấy candidate đầu tiên")
        void returnsAllCandidates_inOrderOfAppearance() {
            // given
            String content = "KDAB12345678 roi KDXY98765432";

            // when
            List<String> candidates = extractor.extractDepositCodeCandidates(content, null);
            Optional<String> first = extractor.extractDepositCode(content, null);

            // then
            assertThat(candidates).containsExactly("KDAB12345678", "KDXY98765432");
            assertThat(first).contains("KDAB12345678");
        }
    }

    @Nested
    @DisplayName(" khi thiếu code ")
    class MissingCode {

        @ParameterizedTest(name = "[{index}] \"{0}\" → rỗng")
        @NullAndEmptySource
        @ValueSource(strings = {"   ", "chuyen khoan khong ma", "CK 100000 VND"})
        @DisplayName("thiếu code (null/rỗng/khoảng trắng/nội dung không có mã) → rỗng, không bao giờ null")
        void returnsEmpty_whenNoCodePresent(String content) {
            // when/then
            assertThat(extractor.extractDepositCode(content, null)).isEmpty();
            assertThat(extractor.extractDepositCodeCandidates(content, null)).isEmpty();
        }

        @Test
        @DisplayName("content không có code nhưng đối số code có → dùng code từ đối số")
        void fallsBackToCodeArgument() {
            // when/then
            assertThat(extractor.extractDepositCode("chuyen khoan", "kdab12345678")).contains("KDAB12345678");
            assertThat(extractor.extractDepositCode(null, "KDAB12345678")).contains("KDAB12345678");
        }

        @Test
        @DisplayName("content và code đều null → rỗng, không NPE")
        void handlesNullContentAndCode() {
            // when/then
            assertThat(extractor.extractDepositCode(null, null)).isEmpty();
            assertThat(extractor.extractDepositCodeCandidates(null, null)).isEmpty();
        }

        @Test
        @DisplayName("code ở đối số dư ký tự nhiễu quanh nó → vẫn tách được từ chuỗi gộp content + code")
        void extractsFromCodeArgument_withSurroundingNoise() {
            // given — nội dung chỉ có mô tả, đối số code kèm nhãn
            Optional<String> extracted = extractor.extractDepositCode("nap tien don hang 88", "ma: KDAB12345678");

            // then
            assertThat(extracted).contains("KDAB12345678");
        }
    }
}
