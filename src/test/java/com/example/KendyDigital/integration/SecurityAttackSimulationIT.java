package com.example.KendyDigital.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static io.restassured.RestAssured.given;

import com.example.KendyDigital.model.security.AlertStatus;
import com.example.KendyDigital.model.security.SecurityEventType;
import com.example.KendyDigital.model.security.SecuritySeverity;
import com.example.KendyDigital.model.user.UserAccount;
import com.example.KendyDigital.model.user.UserStatus;
import com.example.KendyDigital.repository.IpBanRepository;
import com.example.KendyDigital.repository.SecurityAlertRepository;
import com.example.KendyDigital.repository.SecurityEventRepository;
import com.example.KendyDigital.repository.UserAccountRepository;
import com.example.KendyDigital.repository.specification.SecurityEventSpecifications;
import com.example.KendyDigital.service.security.monitor.SecuritySignal;
import com.example.KendyDigital.service.security.monitor.SecuritySignalService;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;

/**
 * Simulates real attack scenarios end to end against the running application (random local port):
 * detection, response (ban/alert/freeze) AND enforcement (subsequent HTTP 403). No external host or
 * VPS is required: distinct attacker IPs are simulated with the {@code X-Forwarded-For} header,
 * which is honoured because the test client connects from a trusted loopback proxy.
 *
 * <p>HTTP: REST Assured (thay java.net.http.HttpClient). Polling: Awaitility (thay Thread.sleep).
 * Chạy trên PostgreSQL + Redis thật qua {@link AbstractIntegrationIT}.</p>
 */
@TestPropertySource(properties = {
        "app.security.monitor.enabled=true",
        "app.security.monitor.dry-run=false",
        "app.security.monitor.block-enabled=true",
        "app.security.monitor.thresholds.spray-distinct-emails=3",
        "app.security.monitor.thresholds.scanner-requests=2",
        "app.security.monitor.thresholds.webhook-reject-per-ip=3",
        "app.security.monitor.thresholds.two-factor-fail-per-user=3",
        "app.security.monitor.thresholds.password-ok-2fa-fail=2",
        "app.security.monitor.thresholds.rate-limited-per-ip=3",
        "app.security.monitor.auto-ban-allowlist=198.51.100.42",
        "app.rate-limit.enabled=true",
        "app.rate-limit.auth-per-minute=3"
})
@DisplayName("Mô phỏng tấn công: phát hiện → phản ứng (ban/alert/freeze) → thực thi (403)")
class SecurityAttackSimulationIT extends AbstractIntegrationIT {

    private static final String TEST_PASSWORD = "CorrectHorse123!";

    @LocalServerPort
    private int port;

    @Autowired
    private IpBanRepository ipBanRepository;
    @Autowired
    private SecurityAlertRepository securityAlertRepository;
    @Autowired
    private SecurityEventRepository securityEventRepository;
    @Autowired
    private UserAccountRepository userAccountRepository;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private SecuritySignalService securitySignalService;

    @BeforeEach
    void reset() {
        ipBanRepository.deleteAll();
        securityAlertRepository.deleteAll();
    }

    @Test
    @DisplayName("Password spraying: bị ban và chặn HTTP 403 sau đó")
    void passwordSprayingIsBanned() {
        String attackerIp = "203.0.113.10";
        for (int i = 0; i < 3; i++) {
            String email = createActiveUser("spray-" + UUID.randomUUID() + "@example.com").getEmail();
            postJson("/api/auth/login", attackerIp,
                    "{\"email\":\"" + email + "\",\"password\":\"WrongPassword1!\"}");
        }

        assertThat(isBanned(attackerIp)).as("IP should be banned after password spraying").isTrue();
        assertThat(hasOpenAlert("AUTH-02")).as("Password spraying should raise an AUTH-02 alert").isTrue();
        assertBlocked(attackerIp);
    }

    @Test
    @DisplayName("Scanner probes: bị ban và chặn HTTP 403 sau đó")
    void scannerProbesAreBanned() {
        String attackerIp = "203.0.113.20";
        get("/.env", attackerIp);
        get("/wp-admin", attackerIp);

        assertThat(isBanned(attackerIp)).as("IP should be banned after repeated scanner probes").isTrue();
        assertThat(hasOpenAlert("WAF-BAN")).as("Scanner activity should raise a WAF-BAN alert").isTrue();
        assertThat(awaitEvent(SecurityEventType.WAF_SCANNER, attackerIp))
                .as("Scanner event should be persisted").isTrue();
        assertBlocked(attackerIp);
    }

    @Test
    @DisplayName("Honeytoken: alert CRITICAL, ban 24h và HTTP 403 sau đó")
    void honeytokenTriggersCriticalResponse() {
        String attackerIp = "203.0.113.30";
        get("/api/honeytoken", attackerIp);

        assertThat(isBanned(attackerIp)).as("Honeytoken hit should ban the IP").isTrue();
        assertThat(hasOpenAlert("HONEY-01")).as("Honeytoken hit should raise a CRITICAL alert").isTrue();
        assertBlocked(attackerIp);
    }

    @Test
    @DisplayName("Giả mạo chữ ký webhook SePay: bị ban và chặn HTTP 403 sau đó")
    void forgedWebhookSignaturesAreBanned() {
        String attackerIp = "203.0.113.40";
        for (int i = 0; i < 3; i++) {
            postSePayWebhook(attackerIp);
        }

        assertThat(isBanned(attackerIp)).as("IP should be banned after repeated forged webhook signatures").isTrue();
        assertThat(hasOpenAlert("BIZ-04")).as("Forged webhooks should raise a BIZ-04 alert").isTrue();
        assertBlocked(attackerIp);
    }

    @Test
    @DisplayName("SQL injection và path traversal được phát hiện (WAF-01 / WAF-03)")
    void webAttackPatternsAreDetected() {
        String sqlIp = "203.0.113.50";
        get("/api/services?search=1%27%20UNION%20SELECT", sqlIp);
        assertThat(awaitEvent(SecurityEventType.WAF_SQLI, sqlIp))
                .as("SQL injection should persist a WAF_SQLI event").isTrue();

        String traversalIp = "203.0.113.51";
        get("/api/files?path=../../etc/passwd", traversalIp);
        assertThat(awaitEvent(SecurityEventType.WAF_TRAVERSAL, traversalIp))
                .as("Path traversal should persist a WAF_TRAVERSAL event").isTrue();
    }

    @Test
    @DisplayName("Dùng lại token session đã revoke bị từ chối (401) và raises AUTH-11")
    void revokedTokenReuseRaisesAlert() {
        String ip = "203.0.113.60";
        UserAccount user = createActiveUser("revoke-" + UUID.randomUUID() + "@example.com");
        String token = login(user.getEmail(), TEST_PASSWORD, ip);

        postWithBearer("/api/auth/logout", ip, token);

        int status = getWithBearer("/api/me", ip, token).statusCode();
        assertThat(status).as("A revoked token must be rejected (got " + status + ")").isIn(401, 403);
        assertThat(hasOpenAlert("AUTH-11")).as("Reusing a revoked token should raise AUTH-11").isTrue();
    }

    @Test
    @DisplayName("Brute force mã 2FA raises AUTH-05 / AUTH-06")
    void twoFactorBruteForceRaisesAlert() {
        String ip = "203.0.113.70";
        UserAccount user = createActiveUser("twofa-" + UUID.randomUUID() + "@example.com");
        user.enableTwoFactor("JBSWY3DPEHPK3PXP", null);
        userAccountRepository.save(user);

        for (int i = 0; i < 3; i++) {
            postJson("/api/auth/login", ip,
                    "{\"email\":\"" + user.getEmail() + "\",\"password\":\"" + TEST_PASSWORD
                            + "\",\"twoFactorCode\":\"000000\"}");
        }

        assertThat(hasOpenAlert("AUTH-05")).as("2FA brute force should raise AUTH-05").isTrue();
    }

    @Test
    @DisplayName("Chuỗi chiếm quyền tài khoản (AUTH-13) tự đóng băng ví với alert CRITICAL")
    void accountTakeoverChainFreezesWallet() {
        UserAccount user = createActiveUser("takeover-" + UUID.randomUUID() + "@example.com");

        securitySignalService.record(SecuritySignal
                .of(SecurityEventType.PASSWORD_RESET, SecuritySeverity.HIGH, "203.0.113.80")
                .user(user.getId()).metadata("admin=false").build());
        securitySignalService.record(SecuritySignal
                .of(SecurityEventType.TWO_FACTOR_DISABLED, SecuritySeverity.HIGH, "203.0.113.80")
                .user(user.getId()).metadata("admin=false").build());

        assertThat(userAccountRepository.findById(user.getId()).orElseThrow().isWalletFrozen())
                .as("Wallet should be frozen after the takeover chain").isTrue();
        assertThat(hasOpenAlert("AUTH-13")).as("Takeover chain should raise a CRITICAL AUTH-13 alert").isTrue();
    }

    @Test
    @DisplayName("False positive: user bình thường đăng nhập sai 1 lần không bị ban")
    void normalUserIsNotFalselyBanned() {
        String normalIp = "198.51.100.5";
        postJson("/api/auth/login", normalIp, "{\"email\":\"nobody@example.com\",\"password\":\"whatever\"}");

        assertThat(isBanned(normalIp)).as("A single failed login must not ban a normal user").isFalse();
        assertThat(get("/api/services", normalIp).statusCode())
                .as("Normal user must still reach permitted endpoints").isEqualTo(200);
    }

    @Test
    @DisplayName("False positive: IP trong allowlist bị phát hiện nhưng không bao giờ bị auto-ban")
    void allowlistedIpIsNeverBanned() {
        String allowlistedIp = "198.51.100.42";
        get("/.env", allowlistedIp);
        get("/wp-admin", allowlistedIp);
        get("/phpmyadmin", allowlistedIp);

        assertThat(isBanned(allowlistedIp)).as("An allowlisted IP must never be auto-banned").isFalse();
        assertThat(get("/api/services", allowlistedIp).statusCode())
                .as("Allowlisted IP must remain able to reach the app").isEqualTo(200);
    }

    @Test
    @DisplayName("Lạm dụng vượt rate-limit trả HTTP 429 và raises ABUSE-01")
    void rateLimitAbuseIsThrottled() {
        String attackerIp = "203.0.113.90";
        int throttled = 0;
        for (int i = 0; i < 8; i++) {
            Response response = postJson("/api/auth/forgot-password", attackerIp,
                    "{\"email\":\"nobody@example.com\"}");
            if (response.statusCode() == 429) {
                throttled++;
            }
        }

        assertThat(throttled).as("Rate limit must return HTTP 429").isPositive();
        assertThat(hasOpenAlert("ABUSE-01")).as("Repeated 429s should raise ABUSE-01").isTrue();
    }

    // --- helpers ------------------------------------------------------------------------------

    private String base() {
        return "http://localhost:" + port;
    }

    private UserAccount createActiveUser(String email) {
        UserAccount user = new UserAccount("Test User", email, null, passwordEncoder.encode(TEST_PASSWORD));
        user.setStatus(UserStatus.ACTIVE);
        return userAccountRepository.save(user);
    }

    private String login(String email, String password, String ip) {
        Response response = postJson("/api/auth/login", ip,
                "{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}");
        assertThat(response.statusCode())
                .as("Login should succeed: " + response.body().asString())
                .isEqualTo(200);
        return response.jsonPath().getString("accessToken");
    }

    private Response postJson(String path, String ip, String json) {
        return given().baseUri(base())
                .header("X-Forwarded-For", ip)
                .contentType(ContentType.JSON)
                .body(json)
                .when().post(path)
                .then().extract().response();
    }

    private Response postWithBearer(String path, String ip, String token) {
        return given().baseUri(base())
                .header("X-Forwarded-For", ip)
                .header("Authorization", "Bearer " + token)
                .when().post(path)
                .then().extract().response();
    }

    private Response get(String path, String ip) {
        return given().baseUri(base())
                .header("X-Forwarded-For", ip)
                .when().get(path)
                .then().extract().response();
    }

    private Response getWithBearer(String path, String ip, String token) {
        return given().baseUri(base())
                .header("X-Forwarded-For", ip)
                .header("Authorization", "Bearer " + token)
                .when().get(path)
                .then().extract().response();
    }

    private void postSePayWebhook(String ip) {
        given().baseUri(base())
                .header("X-Forwarded-For", ip)
                .contentType(ContentType.JSON)
                .header("X-SePay-Api-Key", "test-api-key")
                .header("X-SePay-Signature", "deadbeef")
                .body("{}")
                .when().post("/api/webhooks/sepay")
                .then().extract().response();
    }

    private void assertBlocked(String ip) {
        assertThat(get("/api/services", ip).statusCode())
                .as("A banned IP must be rejected with HTTP 403 on subsequent requests")
                .isEqualTo(403);
    }

    private boolean isBanned(String ip) {
        return !ipBanRepository.findActiveByIpOrCidr(ip, Instant.now()).isEmpty();
    }

    private boolean hasOpenAlert(String ruleCode) {
        return securityAlertRepository.findAllByStatusOrderByLastSeenDesc(AlertStatus.OPEN, PageRequest.of(0, 200))
                .stream().anyMatch(alert -> ruleCode.equals(alert.getRuleCode()));
    }

    /** Chờ security event được persist bất đồng bộ — Awaitility thay vòng poll Thread.sleep. */
    private boolean awaitEvent(SecurityEventType type, String ip) {
        try {
            await().atMost(Duration.ofSeconds(5))
                    .pollInterval(Duration.ofMillis(100))
                    .untilAsserted(() -> {
                        var spec = SecurityEventSpecifications.searchEvents(type, null, ip, null, null, null);
                        assertThat(securityEventRepository.findAll(spec, PageRequest.of(0, 10)))
                                .as("Security event " + type + " from IP " + ip + " should be persisted")
                                .isNotEmpty();
                    });
            return true;
        } catch (ConditionTimeoutException timeout) {
            return false;
        }
    }
}
