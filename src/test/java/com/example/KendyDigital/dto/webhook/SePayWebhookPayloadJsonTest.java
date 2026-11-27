package com.example.KendyDigital.dto.webhook;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.json.JsonTest;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import com.example.KendyDigital.dto.webhook.request.SePayWebhookPayload;

/**
 * Slice test {@code @JsonTest} cho payload webhook SePay — cổng tiền vào ví.
 * <p>Spring Boot 4 dùng Jackson 3 ({@code tools.jackson.databind.ObjectMapper});
 * DTO vẫn dùng annotation {@code com.fasterxml.jackson.annotation} (Jackson 3 đọc được).
 * Webhook là cổng tiền: unknown field của SePay phải bị bỏ qua, không được làm fail.</p>
 */
@JsonTest
@DisplayName("SePayWebhookPayload — JSON của webhook SePay (Jackson 3)")
class SePayWebhookPayloadJsonTest {

    @Autowired
    private ObjectMapper objectMapper;

    /** Payload hợp lệ với đủ 12 field chuẩn mà SePay gửi. */
    private SePayWebhookPayload fullPayload() {
        return new SePayWebhookPayload(
                1_234_567L,
                "MBBank",
                "2026-11-27 10:15:30",
                "0123456789",
                "KENDY-DIGITAL",
                "CD2500000000001",
                "ND CK KENDY DEP-abc12345 so tien 100000VND",
                "in",
                "Chuyen tien",
                new BigDecimal("100000.00"),
                new BigDecimal("5000000.00"),
                "TF25092710153001");
    }

    @Nested
    @DisplayName(" khi serialize payload thành JSON ")
    class Serialize {

        @Test
        @DisplayName("chứa đủ 12 field chuẩn của webhook SePay")
        void writesAllStandardFields() {
            // when
            String json = objectMapper.writeValueAsString(fullPayload());

            // then — đủ các key chuẩn
            assertThat(json).contains(
                    "\"id\"",
                    "\"gateway\"",
                    "\"transactionDate\"",
                    "\"accountNumber\"",
                    "\"subAccount\"",
                    "\"code\"",
                    "\"content\"",
                    "\"transferType\"",
                    "\"description\"",
                    "\"transferAmount\"",
                    "\"accumulated\"",
                    "\"referenceCode\"");
        }

        @Test
        @DisplayName("không sinh thêm field lạ ngoài 12 field khai báo")
        void writesExactlyTwelveFields_noMore() {
            // when
            JsonNode node = objectMapper.readTree(objectMapper.writeValueAsString(fullPayload()));

            // then — đúng 12 field, không dư
            assertThat(node.size()).isEqualTo(12);
        }
    }

    @Nested
    @DisplayName(" khi deserialize JSON gửi từ SePay ")
    class Deserialize {

        @Test
        @DisplayName("field lạ của SePay (unknown property) bị bỏ qua, không làm fail")
        void ignoresUnknownFields_withoutFailing() {
            // given — SePay có thể bổ sung field mới bất cứ lúc nào
            String json = """
                    {
                      "id": 990001,
                      "gateway": "MBBank",
                      "transactionDate": "2026-11-27 10:15:30",
                      "accountNumber": "0123456789",
                      "subAccount": "KENDY-DIGITAL",
                      "code": "CD2500000000001",
                      "content": "ND CK KENDY DEP-abc12345 so tien 100000VND",
                      "transferType": "in",
                      "description": "Chuyen tien",
                      "transferAmount": 100000.00,
                      "accumulated": 5000000.00,
                      "referenceCode": "TF25092710153001",
                      "newFieldFromSepay": "future-proof",
                      "anotherUnknownField": 42
                    }
                    """;

            // when
            SePayWebhookPayload payload = objectMapper.readValue(json, SePayWebhookPayload.class);

            // then — các field chuẩn đọc đúng
            assertThat(payload.id()).isEqualTo(990001L);
            assertThat(payload.gateway()).isEqualTo("MBBank");
            assertThat(payload.transferType()).isEqualTo("in");
            assertThat(payload.transferAmount()).isEqualByComparingTo(new BigDecimal("100000.00"));
            assertThat(payload.referenceCode()).isEqualTo("TF25092710153001");

            // and — serialize lại thì field lạ không lọt vào JSON
            String roundTripped = objectMapper.writeValueAsString(payload);
            assertThat(roundTripped).doesNotContain("newFieldFromSepay", "anotherUnknownField");
        }

        @Test
        @DisplayName("payload thiếu field (rút gọn) → không fail, field còn lại thành null")
        void toleratesMissingFields_withNullDefaults() {
            // given — chỉ 3 field, thiếu các field khác
            String json = """
                    {
                      "id": 1,
                      "transferType": "in",
                      "content": "ND CK KENDY DEP-abc12345"
                    }
                    """;

            // when
            SePayWebhookPayload payload = objectMapper.readValue(json, SePayWebhookPayload.class);

            // then — không ném exception, field thiếu là null
            assertThat(payload.id()).isEqualTo(1L);
            assertThat(payload.transferType()).isEqualTo("in");
            assertThat(payload.content()).isEqualTo("ND CK KENDY DEP-abc12345");
            assertThat(payload.gateway()).isNull();
            assertThat(payload.transferAmount()).isNull();
        }

        @Test
        @DisplayName("round-trip serialize → deserialize giữ nguyên dữ liệu")
        void roundTrip_preservesAllFields() {
            // given
            SePayWebhookPayload original = fullPayload();

            // when
            String json = objectMapper.writeValueAsString(original);
            SePayWebhookPayload restored = objectMapper.readValue(json, SePayWebhookPayload.class);

            // then — giá trị tiền không sai số, mọi field khớp
            assertThat(restored).isEqualTo(original);
        }
    }
}
