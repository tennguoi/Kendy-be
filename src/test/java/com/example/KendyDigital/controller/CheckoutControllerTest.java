package com.example.KendyDigital.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.server.ResponseStatusException;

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
import com.example.KendyDigital.config.SecurityConfig;
import com.example.KendyDigital.dto.checkout.response.CheckoutResponse;
import com.example.KendyDigital.model.checkout.CheckoutStatus;
import com.example.KendyDigital.model.user.UserRole;
import com.example.KendyDigital.security.ApiKeyAuthenticationFilter;
import com.example.KendyDigital.security.BearerTokenAuthenticationFilter;
import com.example.KendyDigital.security.OAuth2AuthenticationFailureHandler;
import com.example.KendyDigital.security.OAuth2AuthenticationSuccessHandler;
import com.example.KendyDigital.service.checkout.CheckoutService;
import com.example.KendyDigital.testsupport.web.WebMvcSliceSupport;

/**
 * Slice test CheckoutController — mua service bằng số dư ví.
 *
 * <p>Lưu ý hành vi thật: controller trả {@link CheckoutResponse} trực tiếp (không
 * ResponseEntity/@ResponseStatus) → HTTP 200, KHÔNG phải 201.</p>
 */
@WebMvcTest(CheckoutController.class)
@Import({ApiExceptionHandler.class, SecurityConfig.class, WebMvcSliceSupport.OAuth2ClientTestConfig.class})
@EnableConfigurationProperties(AppSecurityProperties.class)
@DisplayName("CheckoutController — /api/checkout")
class CheckoutControllerTest {

    private static final Long USER_ID = 4210L;
    private static final String USER_EMAIL = "checkout-user-4210@example.com";
    private static final String CHECKOUT_PATH = "/api/checkout/service";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private CheckoutService checkoutService;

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
     * Filter bị mock nên không chạy logic thật; nhưng doFilter của OncePerRequestFilter KHÔNG final —
     * để mock mặc định (no-op) thì filter chain đứt, request không bao giờ tới controller.
     */
    @BeforeEach
    void letMockedFiltersPassThrough() throws Exception {
        WebMvcSliceSupport.passThroughFilters(bearerTokenAuthenticationFilter, apiKeyAuthenticationFilter,
                requestIdFilter, rateLimitFilter, maintenanceModeFilter, serverTimeFilter,
                securityHeadersFilter, ipBanFilter, attackPatternFilter, securityResponseSignalFilter);
    }

    // ---------- helper ----------

    /** Principal mô phỏng đúng thứ BearerTokenAuthenticationFilter tạo: AuthenticatedUser + ROLE_<role>. */
    private static RequestPostProcessor asUser() {
        return WebMvcSliceSupport.authenticatedUser(USER_ID, USER_EMAIL, UserRole.USER);
    }

    private static CheckoutResponse checkoutResponse(String checkoutCode, CheckoutStatus status, UUID serviceId) {
        return new CheckoutResponse(
                checkoutCode,
                status,
                serviceId,
                "Boost Fanpage 1000",
                new BigDecimal("250000.00"),
                new BigDecimal("280000.00"),
                new BigDecimal("30000.00"),
                "WELCOME10",
                "Dang cho thanh toan",
                null,
                null,
                Instant.now());
    }

    private static CheckoutResponse checkoutResponse(String checkoutCode, CheckoutStatus status) {
        return checkoutResponse(checkoutCode, status, UUID.randomUUID());
    }

    private static String validBody(UUID serviceId, String idempotencyKey) {
        return """
                {
                  "serviceId": "%s",
                  "inputData": "https://example.com/fanpage/kendy",
                  "idempotencyKey": "%s",
                  "couponCode": "WELCOME10"
                }""".formatted(serviceId, idempotencyKey);
    }

    private ResultActions postCheckout(RequestPostProcessor auth, String body) throws Exception {
        return mockMvc.perform(post(CHECKOUT_PATH)
                .with(auth)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    @Nested
    @DisplayName(" khi TẠO checkout (POST /api/checkout/service) ")
    class CreateServiceCheckout {

        @Test
        @DisplayName("JWT user thường hợp lệ → 200 + shape JSON đầy đủ, không kèm deposit/order")
        void returns200_withJsonShape_whenRequestValid() throws Exception {
            // given
            var serviceId = UUID.randomUUID();
            String checkoutCode = "CK-" + UUID.randomUUID();
            when(checkoutService.createServiceCheckout(eq(USER_ID), any()))
                    .thenReturn(checkoutResponse(checkoutCode, CheckoutStatus.PENDING_PAYMENT, serviceId));

            // when
            postCheckout(asUser(), validBody(serviceId, "IDE-" + UUID.randomUUID()))
                    // then — controller trả DTO trực tiếp → 200 (không phải 201)
                    .andExpect(status().isOk())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                    .andExpect(jsonPath("$.checkoutCode").value(checkoutCode))
                    .andExpect(jsonPath("$.status").value("PENDING_PAYMENT"))
                    .andExpect(jsonPath("$.serviceId").value(serviceId.toString()))
                    .andExpect(jsonPath("$.serviceName").value("Boost Fanpage 1000"))
                    .andExpect(jsonPath("$.amount").value(250000.0))
                    .andExpect(jsonPath("$.originalAmount").value(280000.0))
                    .andExpect(jsonPath("$.discountAmount").value(30000.0))
                    .andExpect(jsonPath("$.couponCode").value("WELCOME10"))
                    .andExpect(jsonPath("$.deposit").doesNotExist())
                    .andExpect(jsonPath("$.order").doesNotExist());

            // then — service nhận đúng userId của principal
            verify(checkoutService).createServiceCheckout(eq(USER_ID), any());
        }

        @Test
        @DisplayName("Cùng idempotencyKey gửi 2 lần → cả 2 trả CÙNG checkoutCode (service nhận cùng key 2 lần)")
        void returnsSameSession_whenSameIdempotencyKeySentTwice() throws Exception {
            // given — service idempotent: 2 lần gọi cùng key trả cùng session
            String idempotencyKey = "IDE-20261127-" + UUID.randomUUID();
            String checkoutCode = "CK-" + UUID.randomUUID();
            when(checkoutService.createServiceCheckout(eq(USER_ID), any()))
                    .thenReturn(checkoutResponse(checkoutCode, CheckoutStatus.PENDING_PAYMENT));
            String body = validBody(UUID.randomUUID(), idempotencyKey);

            // when — gửi 2 lần liên tiếp cùng body
            var first = postCheckout(asUser(), body)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.checkoutCode").value(checkoutCode));
            var second = postCheckout(asUser(), body)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.checkoutCode").value(checkoutCode));

            // then — session trả về giống nhau từng byte
            assertThat(first.andReturn().getResponse().getContentAsString())
                    .isEqualTo(second.andReturn().getResponse().getContentAsString());
            verify(checkoutService, times(2)).createServiceCheckout(eq(USER_ID),
                    argThat(request -> idempotencyKey.equals(request.idempotencyKey())));
        }

        @Test
        @DisplayName("Thiếu serviceId (@NotNull) → 400 + code VALIDATION + details trỏ đúng trường")
        void returns400_withFieldError_whenServiceIdMissing() throws Exception {
            // given — body không có serviceId
            String body = """
                    {"inputData": "https://example.com/fanpage/kendy"}""";

            // when
            postCheckout(asUser(), body)
                    // then
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.status").value(400))
                    .andExpect(jsonPath("$.code").value("VALIDATION"))
                    .andExpect(jsonPath("$.details[0].field").value("serviceId"));

            // then — không chạm service
            verify(checkoutService, times(0)).createServiceCheckout(any(), any());
        }

        @Test
        @DisplayName("inputData quá 10.000 ký tự (@Size) → 400 + details trỏ field inputData")
        void returns400_whenInputDataExceedsMaxSize() throws Exception {
            // given — 10.001 ký tự
            String oversized = "x".repeat(10_001);
            String body = """
                    {"serviceId": "%s", "inputData": "%s"}""".formatted(UUID.randomUUID(), oversized);

            // when
            postCheckout(asUser(), body)
                    // then
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION"))
                    .andExpect(jsonPath("$.details[0].field").value("inputData"));

            verify(checkoutService, times(0)).createServiceCheckout(any(), any());
        }

        @Test
        @DisplayName("Service ném FORBIDDEN 'User is not active' (INACTIVE) → 403 + code FORBIDDEN")
        void returns403_whenUserIsInactive() throws Exception {
            // given — nghiệp vụ thật của CheckoutServiceImpl: user INACTIVE → FORBIDDEN
            when(checkoutService.createServiceCheckout(eq(USER_ID), any()))
                    .thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "User is not active"));

            // when
            postCheckout(asUser(), validBody(UUID.randomUUID(), "IDE-" + UUID.randomUUID()))
                    // then
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("FORBIDDEN"))
                    .andExpect(jsonPath("$.message").value("User is not active"));
        }

        @Test
        @DisplayName("Không có token → AuthorizationFilter chặn trước controller (entry point mặc định → 403)")
        void rejectsUnauthenticatedRequest_whenNoToken() throws Exception {
            // when — không .with(...)
            mockMvc.perform(post(CHECKOUT_PATH)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(validBody(UUID.randomUUID(), "IDE-" + UUID.randomUUID())))
                    // then — chuỗi API không bật httpBasic/formLogin → ExceptionTranslationFilter
                    // dùng Http403ForbiddenEntryPoint mặc định của Spring Security 7 → 403 (không phải 401)
                    .andExpect(status().isForbidden());

            verify(checkoutService, times(0)).createServiceCheckout(any(), any());
        }
    }

    @Nested
    @DisplayName(" khi TRA CỨU trạng thái (GET /api/checkout/{checkoutCode}/status) ")
    class GetCheckoutStatus {

        @Test
        @DisplayName("User chủ session → 200 + checkoutCode/status")
        void returns200_withStatus_whenOwnerQueries() throws Exception {
            // given
            String checkoutCode = "CK-" + UUID.randomUUID();
            when(checkoutService.getStatus(eq(USER_ID), eq(checkoutCode)))
                    .thenReturn(checkoutResponse(checkoutCode, CheckoutStatus.ORDER_CREATED));

            // when
            mockMvc.perform(get("/api/checkout/{checkoutCode}/status", checkoutCode).with(asUser()))
                    // then
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.checkoutCode").value(checkoutCode))
                    .andExpect(jsonPath("$.status").value("ORDER_CREATED"));
        }

        @Test
        @DisplayName("Session của user khác (IDOR) → 404 + code NOT_FOUND")
        void returns404_whenCheckoutBelongsToAnotherUser() throws Exception {
            // given — code tồn tại nhưng thuộc user khác
            String foreignCode = "CK-" + UUID.randomUUID();
            when(checkoutService.getStatus(eq(USER_ID), eq(foreignCode)))
                    .thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "Checkout not found"));

            // when
            mockMvc.perform(get("/api/checkout/{checkoutCode}/status", foreignCode).with(asUser()))
                    // then
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("NOT_FOUND"))
                    .andExpect(jsonPath("$.message").value("The requested resource was not found."));
        }

        @Test
        @DisplayName("Không có token → 403")
        void rejectsUnauthenticatedRequest_whenNoToken() throws Exception {
            // when
            mockMvc.perform(get("/api/checkout/{checkoutCode}/status", "CK-" + UUID.randomUUID()))
                    // then
                    .andExpect(status().isForbidden());
        }
    }
}
