package com.example.KendyDigital.integration;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.example.KendyDigital.model.deposit.DepositRequest;
import com.example.KendyDigital.model.deposit.DepositStatus;
import com.example.KendyDigital.model.user.UserAccount;
import com.example.KendyDigital.model.user.UserStatus;
import com.example.KendyDigital.repository.DepositRequestRepository;
import com.example.KendyDigital.repository.UserAccountRepository;
import io.restassured.http.ContentType;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * IT webhook SePay trên hạ tầng thật ({@link AbstractIntegrationIT}).
 *
 * <p>Kịch bản tiền: HMAC đúng → ví được cộng <b>đúng 1 lần</b>; gửi trùng (replay) → KHÔNG cộng
 * lần 2 (idempotency); HMAC sai → 401 và không cộng tiền; amount lệch → không cộng tiền.</p>
 *
 * <p>Không gọi SePay thật: test tự tính HMAC-SHA256 với secret biết trước
 * ({@code test-api-key}/{@code test-hmac-secret} trong {@code application-integration.properties}).
 * DepositRequest được seed trực tiếp qua repository — depositCode phải khớp pattern của
 * {@code DepositCodeExtractor}: {@code KD[A-Z0-9]{8,}} (prefix mặc định "KD" từ BankProperties).</p>
 */
@DisplayName("SePay webhook — cộng tiền vào ví đúng 1 lần, idempotent, chặn HMAC sai/amount lệch")
class SePayWebhookIT extends AbstractIntegrationIT {

    private static final String WEBHOOK_PATH = "/api/webhooks/sepay";
    private static final String API_KEY = "test-api-key";
    private static final String HMAC_SECRET = "test-hmac-secret";
    /** Trùng app.bank.account-number trong application-integration.properties — webhook validate STK nhận tiền. */
    private static final String BANK_ACCOUNT_NUMBER = "1234567890";
    private static final String DEPOSIT_AMOUNT = "500000.00";

    @LocalServerPort
    private int port;

    @Autowired
    private UserAccountRepository userAccountRepository;
    @Autowired
    private DepositRequestRepository depositRequestRepository;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    @DisplayName("HMAC đúng → tiền vào ví 1 lần; gửi trùng (replay) → KHÔNG cộng lần 2")
    void validWebhook_creditsWalletOnce_andReplayDoesNotDoubleCredit() {
        // given — deposit PENDING đã seed, ví = 0
        SeededDeposit seeded = seedPendingDeposit(new BigDecimal(DEPOSIT_AMOUNT));
        String body = buildPayload(uniqueSepayId(), "FT-" + UUID.randomUUID(),
                seeded.depositCode(), DEPOSIT_AMOUNT);

        // when — webhook hợp lệ (HMAC đúng)
        given().baseUri(base())
                .header("X-SePay-Api-Key", API_KEY)
                .header("X-SePay-Signature", hmacSha256Hex(body, HMAC_SECRET))
                .contentType(ContentType.JSON)
                .body(body)
                .when().post(WEBHOOK_PATH)
                .then().statusCode(200)
                .body("success", equalTo(true));

        // then — ví được cộng đúng 1 lần, deposit COMPLETED
        assertThat(balanceOf(seeded.userId())).isEqualByComparingTo(DEPOSIT_AMOUNT);
        assertThat(depositStatus(seeded.depositCode())).isEqualTo(DepositStatus.COMPLETED);

        // when — gửi LẠI đúng payload (replay): trùng sepayId + referenceCode → insert bỏ qua
        given().baseUri(base())
                .header("X-SePay-Api-Key", API_KEY)
                .header("X-SePay-Signature", hmacSha256Hex(body, HMAC_SECRET))
                .contentType(ContentType.JSON)
                .body(body)
                .when().post(WEBHOOK_PATH)
                .then().statusCode(200)
                .body("success", equalTo(true));

        // then — idempotency: số dư KHÔNG đổi
        assertThat(balanceOf(seeded.userId()))
                .as("Replay không được cộng tiền lần 2")
                .isEqualByComparingTo(DEPOSIT_AMOUNT);
    }

    @Test
    @DisplayName("HMAC sai → 401 và không cộng tiền")
    void invalidHmac_returns401_andDoesNotCreditWallet() {
        // given — deposit PENDING đã seed, ví = 0
        SeededDeposit seeded = seedPendingDeposit(new BigDecimal(DEPOSIT_AMOUNT));
        String body = buildPayload(uniqueSepayId(), "FT-" + UUID.randomUUID(),
                seeded.depositCode(), DEPOSIT_AMOUNT);

        // when — chữ ký giả (khớp HMAC)
        int status = given().baseUri(base())
                .header("X-SePay-Api-Key", API_KEY)
                .header("X-SePay-Signature", "deadbeef")
                .contentType(ContentType.JSON)
                .body(body)
                .when().post(WEBHOOK_PATH)
                .then().extract().statusCode();

        // then — bị từ chối 401, ví không đổi
        assertThat(status).as("HMAC sai phải bị từ chối với HTTP 401").isEqualTo(401);
        assertThat(balanceOf(seeded.userId()))
                .as("HMAC sai không được cộng tiền")
                .isEqualByComparingTo("0.00");
        assertThat(depositStatus(seeded.depositCode())).isEqualTo(DepositStatus.PENDING);
    }

    @Test
    @DisplayName("Amount lệch so với deposit → không cộng tiền, deposit rơi vào MANUAL_REVIEW")
    void amountMismatch_doesNotCreditWallet_andMarksManualReview() {
        // given — deposit 500.000đ đã seed
        SeededDeposit seeded = seedPendingDeposit(new BigDecimal(DEPOSIT_AMOUNT));
        String body = buildPayload(uniqueSepayId(), "FT-" + UUID.randomUUID(),
                seeded.depositCode(), "999000.00");

        // when — webhook hợp lệ nhưng số tiền chuyển khác số tiền yêu cầu nạp
        given().baseUri(base())
                .header("X-SePay-Api-Key", API_KEY)
                .header("X-SePay-Signature", hmacSha256Hex(body, HMAC_SECRET))
                .contentType(ContentType.JSON)
                .body(body)
                .when().post(WEBHOOK_PATH)
                .then().statusCode(200)
                .body("success", equalTo(true));

        // then — không cộng tiền, deposit chuyển sang MANUAL_REVIEW để đối soát
        assertThat(balanceOf(seeded.userId()))
                .as("Amount lệch không được cộng tiền")
                .isEqualByComparingTo("0.00");
        assertThat(depositStatus(seeded.depositCode())).isEqualTo(DepositStatus.MANUAL_REVIEW);
    }

    // --- helpers ------------------------------------------------------------------------------

    private String base() {
        return "http://localhost:" + port;
    }

    private record SeededDeposit(Long userId, String depositCode) {
    }

    /** Seed user ACTIVE (ví = 0) + DepositRequest PENDING trong 1 transaction. */
    private SeededDeposit seedPendingDeposit(BigDecimal amount) {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        return tx.execute(status -> {
            UserAccount user = new UserAccount("SePay IT User",
                    "sepay-it-" + UUID.randomUUID() + "@example.com", null,
                    passwordEncoder.encode("Password123!"));
            user.setStatus(UserStatus.ACTIVE);
            user.setBalance(new BigDecimal("0.00"));
            // Phải dùng entity do save() trả về (đã có id) — DepositRequest.user không cascade,
            // deposit tham chiếu user transient sẽ bị Hibernate từ chối (TransientPropertyValueException).
            user = userAccountRepository.save(user);

            String depositCode = "KD" + UUID.randomUUID().toString()
                    .replace("-", "").substring(0, 12).toUpperCase(Locale.ROOT);
            DepositRequest deposit = new DepositRequest(
                    depositCode,
                    user,
                    amount.setScale(2, RoundingMode.HALF_UP),
                    "TestBank",
                    BANK_ACCOUNT_NUMBER,
                    "TEST OWNER",
                    "Nap tien " + depositCode,
                    Instant.now().plus(Duration.ofMinutes(30)));
            depositRequestRepository.save(deposit);
            return new SeededDeposit(user.getId(), depositCode);
        });
    }

    /** Payload SePay chuẩn — content chứa depositCode để DepositCodeExtractor tìm thấy. */
    private String buildPayload(Long sepayId, String referenceCode, String depositCode, String amountPlain) {
        return """
                {
                  "id": %d,
                  "gateway": "MBBank",
                  "transactionDate": "%s",
                  "accountNumber": "%s",
                  "code": "",
                  "content": "Thanh toan %s",
                  "transferType": "IN",
                  "description": "SePay IT",
                  "transferAmount": %s,
                  "accumulated": %s,
                  "referenceCode": "%s"
                }""".formatted(sepayId, Instant.now().toString(), BANK_ACCOUNT_NUMBER,
                depositCode, amountPlain, amountPlain, referenceCode);
    }

    /** sepayId unique theo test (cột bank_transactions.sepay_id có UNIQUE constraint). */
    private static Long uniqueSepayId() {
        return Math.abs(UUID.randomUUID().getMostSignificantBits()) % 900_000_000_000L + 1_000_000_000L;
    }

    /** Tự tính HMAC-SHA256 (hex) như controller expect — KHÔNG gọi SePay thật. */
    private static String hmacSha256Hex(String payload, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException("Cannot compute SePay HMAC for test", exception);
        }
    }

    private BigDecimal balanceOf(Long userId) {
        return userAccountRepository.findById(userId).orElseThrow().getBalance();
    }

    private DepositStatus depositStatus(String depositCode) {
        return depositRequestRepository.findByDepositCode(depositCode).orElseThrow().getStatus();
    }
}
