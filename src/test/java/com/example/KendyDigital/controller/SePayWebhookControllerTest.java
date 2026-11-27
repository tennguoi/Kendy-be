package com.example.KendyDigital.controller;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.example.KendyDigital.common.ApiExceptionHandler;
import com.example.KendyDigital.common.AttackPatternFilter;
import com.example.KendyDigital.common.IpBanFilter;
import com.example.KendyDigital.common.MaintenanceModeFilter;
import com.example.KendyDigital.common.RateLimitFilter;
import com.example.KendyDigital.common.RequestIdFilter;
import com.example.KendyDigital.common.SecurityHeadersFilter;
import com.example.KendyDigital.common.SecurityResponseSignalFilter;
import com.example.KendyDigital.common.ServerTimeFilter;
import com.example.KendyDigital.config.AppSecurityProperties;
import com.example.KendyDigital.config.JacksonConfig;
import com.example.KendyDigital.config.SecurityConfig;
import com.example.KendyDigital.config.SePayWebhookProperties;
import com.example.KendyDigital.dto.webhook.request.SePayWebhookPayload;
import com.example.KendyDigital.security.ApiKeyAuthenticationFilter;
import com.example.KendyDigital.security.BearerTokenAuthenticationFilter;
import com.example.KendyDigital.security.OAuth2AuthenticationFailureHandler;
import com.example.KendyDigital.security.OAuth2AuthenticationSuccessHandler;
import com.example.KendyDigital.service.file_integrations.SePayWebhookSecurityMonitor;
import com.example.KendyDigital.service.file_integrations.SePayWebhookService;
import com.example.KendyDigital.testsupport.web.WebMvcSliceSupport;

/**
 * Slice test webhook SePay — cửa nạp tiền của hệ thống. Endpoint permitAll nên bảo mật
 * nằm ở API key + HMAC ngay trong controller.
 *
 * <p>Điểm chính (Phụ lục C.2): verifyApiKey so sánh bằng {@code MessageDigest.isEqual},
 * verifyHmac, và MỌI lượt reject phải gọi {@code securityMonitor.rejected(...)}.</p>
 */
@WebMvcTest(value = SePayWebhookController.class, properties = {
        "app.sepay.webhook.api-key=" + SePayWebhookControllerTest.VALID_API_KEY,
        "app.sepay.webhook.hmac-secret=" + SePayWebhookControllerTest.VALID_HMAC_SECRET
})
@Import({ApiExceptionHandler.class, SecurityConfig.class, JacksonConfig.class,
        WebMvcSliceSupport.OAuth2ClientTestConfig.class})
@EnableConfigurationProperties({AppSecurityProperties.class, SePayWebhookProperties.class})
@DisplayName("SePayWebhookController — POST /api/webhooks/sepay")
class SePayWebhookControllerTest {

    static final String VALID_API_KEY = "sepay-webhook-api-key-2026";
    static final String VALID_HMAC_SECRET = "sepay-webhook-hmac-secret-2026";

    private static final String API_KEY_HEADER = "X-SePay-Api-Key";
    private static final String SIGNATURE_HEADER = "X-SePay-Signature";
    private static final String CLIENT_IP = "127.0.0.1";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private SePayWebhookService sePayWebhookService;
    @MockitoBean
    private SePayWebhookSecurityMonitor sePayWebhookSecurityMonitor;

    // Mock TẤT CẢ bean mà SecurityConfig cần (filter mock → pass-through, không chạy logic thật)
    @MockitoBean
    private BearerTokenAuthenticationFilter bearerTokenAuthenticationFilter;
    @MockitoBean
    private ApiKeyAuthenticationFilter apiKeyAuthenticationFilter;
    @MockitoBean
    private RequestIdFilter requestIdFilter;
    @MockitoBean
    private RateLimitFilter rateLimitFilter;
    @MockitoBean
    private MaintenanceModeFilter maintenanceModeFilter;
    @MockitoBean
    private ServerTimeFilter serverTimeFilter;
    @MockitoBean
    private SecurityHeadersFilter securityHeadersFilter;
    @MockitoBean
    private IpBanFilter ipBanFilter;
    @MockitoBean
    private AttackPatternFilter attackPatternFilter;
    @MockitoBean
    private SecurityResponseSignalFilter securityResponseSignalFilter;
    @MockitoBean
    private OAuth2AuthenticationSuccessHandler oAuth2AuthenticationSuccessHandler;
    @MockitoBean
    private OAuth2AuthenticationFailureHandler oAuth2AuthenticationFailureHandler;

    /**
     * Filter bị mock nên không chạy logic thật; nhưng {@code doFilter} của OncePerRequestFilter
     * KHÔNG final — để mock mặc định (no-op) thì filter chain đứt, request không bao giờ tới controller.
     */
    @BeforeEach
    void letMockedFiltersPassThrough() throws Exception {
        WebMvcSliceSupport.passThroughFilters(bearerTokenAuthenticationFilter, apiKeyAuthenticationFilter,
                requestIdFilter, rateLimitFilter, maintenanceModeFilter, serverTimeFilter,
                securityHeadersFilter, ipBanFilter, attackPatternFilter, securityResponseSignalFilter);
    }

    // ---------- helper ----------

    /** Tính HMAC-SHA256 giống hệt controller (hex thường) — dùng để tạo chữ ký hợp lệ. */
    private static String hmacSha256Hex(String rawPayload, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(rawPayload.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException("Không tính được HMAC trong test", exception);
        }
    }

    /** Payload hợp lệ với dữ liệu unique theo lượt test (ASCII để giữ nguyên khi round-trip). */
    private static String webhookPayload(String sepayId, String referenceCode) {
        return """
                {
                  "id": %s,
                  "gateway": "VNBANK",
                  "transactionDate": "2026-11-27 10:15:30",
                  "accountNumber": "0123456789",
                  "subAccount": "KENDY",
                  "code": "eB4pxAxT",
                  "content": "KD998877 %s nap tien",
                  "transferType": "in",
                  "description": "SePay transfer",
                  "transferAmount": 500000.00,
                  "accumulated": 1500000.00,
                  "referenceCode": "%s"
                }""".formatted(sepayId, referenceCode, referenceCode);
    }

    private ResultActions postWebhook(String apiKey, String signature, String rawPayload) throws Exception {
        var request = post("/api/webhooks/sepay")
                .contentType(MediaType.APPLICATION_JSON)
                .content(rawPayload);
        if (apiKey != null) {
            request = request.header(API_KEY_HEADER, apiKey);
        }
        if (signature != null) {
            request = request.header(SIGNATURE_HEADER, signature);
        }
        return mockMvc.perform(request);
    }

    @Nested
    @DisplayName(" khi API key SAI hoặc THIẾU ")
    class ApiKeyVerification {

        @Test
        @DisplayName("API key sai → 401, không xử lý payload, reject KHÔNG tính là lỗi chữ ký")
        void returns401_whenApiKeyIsWrong() throws Exception {
            // given — payload + HMAC đều hợp lệ, chỉ API key sai (unique mỗi lần chạy)
            String rawPayload = webhookPayload("910001", "REF-910001-AAA");

            // when
            postWebhook("sai-api-key-" + System.nanoTime(), hmacSha256Hex(rawPayload, VALID_HMAC_SECRET), rawPayload)
                    // then
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                    .andExpect(jsonPath("$.message").value("Invalid SePay webhook API key"));

            // then — không chạm service; monitor ghi nhận reject (không phải signatureFailure)
            verify(sePayWebhookService, never()).process(any(SePayWebhookPayload.class), anyString());
            verify(sePayWebhookSecurityMonitor).rejected(eq(CLIENT_IP), eq("Invalid SePay webhook API key"), eq(false));
        }

        @Test
        @DisplayName("Thiếu hoàn toàn header API key → 401 (secret so sánh với chuỗi rỗng)")
        void returns401_whenApiKeyHeaderMissing() throws Exception {
            // given
            String rawPayload = webhookPayload("910002", "REF-910002-BBB");

            // when
            postWebhook(null, hmacSha256Hex(rawPayload, VALID_HMAC_SECRET), rawPayload)
                    // then
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

            // then
            verify(sePayWebhookService, never()).process(any(SePayWebhookPayload.class), anyString());
            verify(sePayWebhookSecurityMonitor).rejected(eq(CLIENT_IP), anyString(), eq(false));
        }
    }

    @Nested
    @DisplayName(" khi chữ ký HMAC SAI hoặc THIẾU ")
    class HmacVerification {

        @Test
        @DisplayName("Thiếu signature header → 401 'Missing signature', reject tính là LỖI CHỮ KÝ")
        void returns401_whenSignatureHeaderMissing() throws Exception {
            // given — API key đúng nhưng không có signature
            String rawPayload = webhookPayload("920001", "REF-920001-CCC");

            // when
            postWebhook(VALID_API_KEY, null, rawPayload)
                    // then
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.message").value("Missing SePay webhook signature"));

            // then
            verify(sePayWebhookService, never()).process(any(SePayWebhookPayload.class), anyString());
            verify(sePayWebhookSecurityMonitor).rejected(eq(CLIENT_IP), eq("Missing SePay webhook signature"), eq(true));
        }

        @Test
        @DisplayName("HMAC ký bằng secret khác → 401 'Invalid signature', reject tính là LỖI CHỮ KÝ")
        void returns401_whenHmacSignatureIsWrong() throws Exception {
            // given — chữ ký hợp lệ nhưng của secret khác
            String rawPayload = webhookPayload("920002", "REF-920002-DDD");
            String signatureOfWrongSecret = hmacSha256Hex(rawPayload, "wrong-hmac-secret-" + System.nanoTime());

            // when
            postWebhook(VALID_API_KEY, "sha256=" + signatureOfWrongSecret, rawPayload)
                    // then — tiền tố sha256= được strip nhưng so sánh vẫn fail
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                    .andExpect(jsonPath("$.message").value("Invalid SePay webhook signature"));

            // then
            verify(sePayWebhookService, never()).process(any(SePayWebhookPayload.class), anyString());
            verify(sePayWebhookSecurityMonitor).rejected(eq(CLIENT_IP), eq("Invalid SePay webhook signature"), eq(true));
        }

        @Test
        @DisplayName("HMAC sai đúng 1 ký tự (cùng độ dài) → vẫn 401 — MessageDigest.isEqual an toàn thời gian")
        void returns401_whenSignatureDiffersBySingleCharacter() throws Exception {
            // given
            String rawPayload = webhookPayload("920003", "REF-920003-EEE");
            String expected = hmacSha256Hex(rawPayload, VALID_HMAC_SECRET);
            char flipped = expected.charAt(0) == '0' ? '1' : '0';
            String tampered = flipped + expected.substring(1);

            // when
            postWebhook(VALID_API_KEY, tampered, rawPayload)
                    // then
                    .andExpect(status().isUnauthorized());

            // then
            verify(sePayWebhookSecurityMonitor).rejected(eq(CLIENT_IP), anyString(), eq(true));
        }
    }

    @Nested
    @DisplayName(" khi payload sai định dạng hoặc xử lý lỗi ")
    class PayloadHandling {

        @ParameterizedTest(name = "[{index}] payload = {0}")
        @ValueSource(strings = {
                "khong phai json {{{",
                "[]",
                "{\"id\": \"khong-phai-so\"}"
        })
        @DisplayName("Payload sai định dạng → 400 'Invalid SePay payload', reject KHÔNG tính là lỗi chữ ký")
        void returns400_whenPayloadIsMalformed(String malformedPayload) throws Exception {
            // when — key + HMAC đều hợp lệ nhưng JSON lỗi
            postWebhook(VALID_API_KEY, hmacSha256Hex(malformedPayload, VALID_HMAC_SECRET), malformedPayload)
                    // then
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.status").value(400))
                    .andExpect(jsonPath("$.message").value(Matchers.startsWith("Invalid SePay payload:")));

            // then — không chạm service, monitor ghi reject thường
            verify(sePayWebhookService, never()).process(any(SePayWebhookPayload.class), anyString());
            verify(sePayWebhookSecurityMonitor).rejected(eq(CLIENT_IP), anyString(), eq(false));
        }

        @Test
        @DisplayName("Service ném RuntimeException → exception bay ra ngoài, monitor vẫn ghi reject (không phải lỗi chữ ký)")
        void propagates_andRecordsRejection_whenServiceThrows() {
            // given — request hoàn toàn hợp lệ nhưng nghiệp vụ lỗi
            String rawPayload = webhookPayload("930001", "REF-930001-FFF");
            doThrow(new IllegalStateException("wallet service unavailable"))
                    .when(sePayWebhookService).process(any(SePayWebhookPayload.class), anyString());

            // when/then — exception không được ApiExceptionHandler xử lý → bay ra khỏi MockMvc
            assertThatThrownBy(() -> postWebhook(VALID_API_KEY,
                    "sha256=" + hmacSha256Hex(rawPayload, VALID_HMAC_SECRET), rawPayload))
                    .hasRootCauseInstanceOf(IllegalStateException.class);

            // then — nhánh catch(RuntimeException): reason = tên class, signatureFailure = false
            verify(sePayWebhookService).process(any(SePayWebhookPayload.class), eq(rawPayload));
            verify(sePayWebhookSecurityMonitor).rejected(eq(CLIENT_IP), eq("IllegalStateException"), eq(false));
            verify(sePayWebhookSecurityMonitor, never()).accepted(anyString(), any(), anyString());
        }
    }

    @Nested
    @DisplayName(" khi request HỢP LỆ ")
    class ValidRequest {

        @Test
        @DisplayName("API key + HMAC + payload hợp lệ → 200 {\"success\":true}, service xử lý, monitor accepted")
        void returns200_andProcessesPayload_whenEverythingIsValid() throws Exception {
            // given — payload unique theo test
            String rawPayload = webhookPayload("940001", "REF-940001-GGG");

            // when — chữ ký dùng tiền tố sha256= để kiểm tra normalizeSignature
            postWebhook(VALID_API_KEY, "sha256=" + hmacSha256Hex(rawPayload, VALID_HMAC_SECRET), rawPayload)
                    // then — shape JSON response
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(true));

            // then — controller truyền nguyên payload thô + payload đã parse cho service
            verify(sePayWebhookService).process(
                    argThat(payload -> Long.valueOf(940001L).equals(payload.id())
                            && "REF-940001-GGG".equals(payload.referenceCode())
                            && payload.transferAmount() != null),
                    eq(rawPayload));

            // then — monitor ghi nhận đủ vòng đời received → accepted, không có reject
            verify(sePayWebhookSecurityMonitor).received(eq(CLIENT_IP), anyInt());
            verify(sePayWebhookSecurityMonitor).accepted(eq(CLIENT_IP), eq(940001L), eq("REF-940001-GGG"));
            verify(sePayWebhookSecurityMonitor, never()).rejected(anyString(), anyString(), anyBoolean());
        }

        @Test
        @DisplayName("Payload chỉ có field bắt buộc (các field khác null) vẫn hợp lệ → 200")
        void returns200_whenPayloadHasOnlyCoreFields() throws Exception {
            // given — chỉ id + content, các field khác null
            String rawPayload = """
                    {"id": 940002, "content": "KD998877 REF-940002 nap tien", "referenceCode": "REF-940002-HHH"}""";

            // when
            postWebhook(VALID_API_KEY, hmacSha256Hex(rawPayload, VALID_HMAC_SECRET), rawPayload)
                    // then
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(true));

            // then
            verify(sePayWebhookService).process(
                    argThat(payload -> Long.valueOf(940002L).equals(payload.id())
                            && payload.transferAmount() == null),
                    eq(rawPayload));
        }
    }
}
