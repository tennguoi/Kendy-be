package com.example.KendyDigital.dto.user;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.json.JsonTest;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import com.example.KendyDigital.dto.auth.response.AuthUserResponse;
import com.example.KendyDigital.dto.user.response.UserDashboardResponse;
import com.example.KendyDigital.model.user.UserRole;
import com.example.KendyDigital.model.user.UserStatus;

/**
 * Slice test {@code @JsonTest} chống lộ field nhạy cảm của response public trả về client:
 * {@link UserDashboardResponse} (GET /api/me/dashboard) lồng {@link AuthUserResponse}.
 * <p>Entity {@code UserAccount} chứa {@code passwordHash}/{@code twoFactorSecret}/
 * {@code backupCodes} — response phải được map qua record công khai, JSON không bao giờ
 * được chứa các field này. Spring Boot 4 dùng Jackson 3 ({@code tools.jackson}).</p>
 */
@JsonTest
@DisplayName("UserDashboardResponse — response public không lộ field nhạy cảm")
class UserDashboardResponseJsonTest {

    @Autowired
    private ObjectMapper objectMapper;

    /** User công khai như API trả về — KHÔNG có passwordHash/twoFactorSecret. */
    private AuthUserResponse publicUser() {
        return new AuthUserResponse(
                UUID.fromString("0d0f9c1e-6f4e-4b7a-9f0e-2c3a1b8d5e77"),
                "Nguyễn Văn Tester",
                "tester-9f3a@kendydigital.com",
                "0987654321",
                UserRole.USER,
                UserStatus.ACTIVE,
                new BigDecimal("150000.00"),
                true,
                Instant.parse("2026-01-15T08:00:00Z"),
                null,
                "https://res.cloudinary.com/kendy/avatar.png",
                "vi",
                true);
    }

    /** Dashboard như {@code MeController#dashboard} dựng. */
    private UserDashboardResponse dashboard() {
        return new UserDashboardResponse(
                publicUser(),
                new BigDecimal("150000.00"),
                12L, 2L, 9L, 1L,
                5L, 1L, 4L, new BigDecimal("400000.00"),
                3L, 1L, 2L,
                20L,
                new BigDecimal("250000.00"),
                new BigDecimal("50000.00"));
    }

    @Nested
    @DisplayName(" khi serialize response trả về client ")
    class Serialize {

        @Test
        @DisplayName("KHÔNG chứa passwordHash / twoFactorSecret / backupCodes dù ở dạng nào")
        void writesNoSensitiveFields() {
            // when
            String json = objectMapper.writeValueAsString(dashboard());

            // then — không lộ secret dưới bất kỳ đặt tên nào (camelCase hoặc snake_case)
            assertThat(json).doesNotContain(
                    "passwordHash",
                    "password_hash",
                    "twoFactorSecret",
                    "two_factor_secret",
                    "backupCodes",
                    "backup_codes");
        }

        @Test
        @DisplayName("có đủ field công khai của dashboard và của user lồng bên trong")
        void writesAllPublicFields() {
            // when
            String json = objectMapper.writeValueAsString(dashboard());
            JsonNode node = objectMapper.readTree(json);
            JsonNode user = node.get("user");

            // then — 16 field top-level của dashboard
            assertThat(node.size()).isEqualTo(16);
            assertThat(node.has("user")).isTrue();
            assertThat(node.has("balance")).isTrue();
            assertThat(node.has("orderCount")).isTrue();
            assertThat(node.has("processingOrders")).isTrue();
            assertThat(node.has("depositCount")).isTrue();
            assertThat(node.has("ticketCount")).isTrue();
            assertThat(node.has("walletTransactionCount")).isTrue();
            assertThat(node.has("purchaseAmount")).isTrue();
            assertThat(node.has("refundAmount")).isTrue();

            // and — các field công khai của user (định danh bằng publicId UUID, KHÔNG phải id nội bộ)
            assertThat(user.has("id")).isTrue();
            assertThat(user.has("name")).isTrue();
            assertThat(user.has("email")).isTrue();
            assertThat(user.has("phone")).isTrue();
            assertThat(user.has("role")).isTrue();
            assertThat(user.has("status")).isTrue();
            assertThat(user.has("balance")).isTrue();
            assertThat(user.has("twoFactorEnabled")).isTrue();
            assertThat(user.has("hasPassword")).isTrue();
            assertThat(user.has("locale")).isTrue();
        }
    }

    @Nested
    @DisplayName(" khi deserialize JSON về record ")
    class Deserialize {

        @Test
        @DisplayName("đọc JSON trả đúng giá trị các field công khai")
        void readsPublicFields_fromJson() {
            // given — JSON như client nhận được
            String json = """
                    {
                      "user": {
                        "id": "0d0f9c1e-6f4e-4b7a-9f0e-2c3a1b8d5e77",
                        "name": "Nguyễn Văn Tester",
                        "email": "tester-9f3a@kendydigital.com",
                        "phone": "0987654321",
                        "role": "USER",
                        "status": "ACTIVE",
                        "balance": 150000.00,
                        "twoFactorEnabled": true,
                        "emailVerifiedAt": "2026-01-15T08:00:00Z",
                        "oauthProvider": null,
                        "avatarUrl": "https://res.cloudinary.com/kendy/avatar.png",
                        "locale": "vi",
                        "hasPassword": true
                      },
                      "balance": 150000.00,
                      "orderCount": 12,
                      "processingOrders": 2,
                      "completedOrders": 9,
                      "cancelledOrders": 1,
                      "depositCount": 5,
                      "pendingDeposits": 1,
                      "completedDeposits": 4,
                      "completedDepositAmount": 400000.00,
                      "ticketCount": 3,
                      "pendingAdminTickets": 1,
                      "pendingUserTickets": 2,
                      "walletTransactionCount": 20,
                      "purchaseAmount": 250000.00,
                      "refundAmount": 50000.00
                    }
                    """;

            // when
            UserDashboardResponse restored = objectMapper.readValue(json, UserDashboardResponse.class);

            // then — các field công khai đọc đúng
            assertThat(restored.user().id())
                    .isEqualTo(UUID.fromString("0d0f9c1e-6f4e-4b7a-9f0e-2c3a1b8d5e77"));
            assertThat(restored.user().email()).isEqualTo("tester-9f3a@kendydigital.com");
            assertThat(restored.user().role()).isEqualTo(UserRole.USER);
            assertThat(restored.user().status()).isEqualTo(UserStatus.ACTIVE);
            assertThat(restored.balance()).isEqualByComparingTo(new BigDecimal("150000.00"));
            assertThat(restored.orderCount()).isEqualTo(12L);
            assertThat(restored.completedDepositAmount()).isEqualByComparingTo(new BigDecimal("400000.00"));

            // and — khớp nguyên response gốc (kể cả Instant theo ISO-8601)
            assertThat(restored).isEqualTo(dashboard());
        }

        @Test
        @DisplayName("round-trip serialize → deserialize giữ nguyên dữ liệu")
        void roundTrip_preservesAllFields() {
            // given
            UserDashboardResponse original = dashboard();

            // when
            String json = objectMapper.writeValueAsString(original);
            UserDashboardResponse restored = objectMapper.readValue(json, UserDashboardResponse.class);

            // then — số tiền, số đếm, instant không sai lệch
            assertThat(restored).isEqualTo(original);
        }
    }
}
