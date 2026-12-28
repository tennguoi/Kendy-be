package com.example.KendyDigital.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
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
import com.example.KendyDigital.dto.order.response.OrderResponse;
import com.example.KendyDigital.model.order.OrderStatus;
import com.example.KendyDigital.model.user.UserRole;
import com.example.KendyDigital.security.ApiKeyAuthenticationFilter;
import com.example.KendyDigital.security.BearerTokenAuthenticationFilter;
import com.example.KendyDigital.security.OAuth2AuthenticationFailureHandler;
import com.example.KendyDigital.security.OAuth2AuthenticationSuccessHandler;
import com.example.KendyDigital.service.order.AdminOrderManagerService;
import com.example.KendyDigital.service.order.OrderService;
import com.example.KendyDigital.testsupport.web.WebMvcSliceSupport;

/**
 * Slice test OrderController — MockMvc + SecurityConfig thật, filter bảo mật bị mock
 * (pass-through) và service bị mock nên không đụng DB/Redis.
 *
 * <p>Bao phủ: tạo đơn + shape JSON, phân trang, IDOR (mã đơn người khác → 404),
 * huỷ đơn (200/409), refund admin (403 role thường / 200 admin), 400 validation.</p>
 *
 * <p>Lưu ý hành vi thật đã kiểm chứng: SecurityConfig không cấu hình cơ chế xác thực nào
 * (httpBasic/formLogin đều disable) nên request KHÔNG token bị entry point mặc định
 * {@code Http403ForbiddenEntryPoint} chặn bằng 403, không phải 401.</p>
 */
@WebMvcTest(OrderController.class)
@Import({ApiExceptionHandler.class, SecurityConfig.class, WebMvcSliceSupport.OAuth2ClientTestConfig.class})
@EnableConfigurationProperties(AppSecurityProperties.class)
class OrderControllerTest {

    private static final Long USER_ID = 42L;
    private static final Long ADMIN_ID = 7L;
    private static final String USER_EMAIL = "user-42@example.com";
    private static final String ADMIN_EMAIL = "admin-7@example.com";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private OrderService orderService;
    @MockitoBean
    private AdminOrderManagerService adminOrderManagerService;

    // ⚠️ Boot 4: @MockBean ĐÃ BỊ XÓA — dùng @MockitoBean. Mock TẤT CẢ bean mà SecurityConfig cần:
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

    @BeforeEach
    void letMockedFiltersPassThrough() throws Exception {
        // Filter mock không chuyển tiếp chain.doFilter thì request bị "đứt ngang" → 200 rỗng
        WebMvcSliceSupport.passThroughFilters(bearerTokenAuthenticationFilter, apiKeyAuthenticationFilter,
                requestIdFilter, rateLimitFilter, maintenanceModeFilter, serverTimeFilter,
                securityHeadersFilter, ipBanFilter, attackPatternFilter, securityResponseSignalFilter);
    }

    private static RequestPostProcessor user() {
        return WebMvcSliceSupport.authenticatedUser(USER_ID, USER_EMAIL, UserRole.USER);
    }

    private static RequestPostProcessor admin() {
        return WebMvcSliceSupport.authenticatedUser(ADMIN_ID, ADMIN_EMAIL, UserRole.ADMIN);
    }

    private static OrderResponse orderResponse(String orderCode, OrderStatus status) {
        return new OrderResponse(
                UUID.randomUUID(), orderCode, UUID.randomUUID(), UUID.randomUUID(),
                "Gia hạn bản quyền", "SUBSCRIPTION",
                new BigDecimal("199000.00"), new BigDecimal("219000.00"), new BigDecimal("20000.00"),
                "SAVE20K",
                null, null,
                status,
                null, null, null,
                null,
                null, null, null, null, null,
                null, null, List.of(),
                null, null, null, null, null,
                Instant.now());
    }

    @Nested
    @DisplayName(" khi TẠO đơn (POST /api/orders) ")
    class CreateOrder {

        @Test
        @DisplayName("trả 200 + shape JSON đúng (orderCode, amount, status) — controller không có @ResponseStatus(CREATED) nên là 200 chứ không phải 201")
        void returns200WithOrderShape_whenCreateValid() throws Exception {
            // given
            String orderCode = "ORD-" + UUID.randomUUID();
            given(orderService.create(eq(USER_ID), any()))
                    .willReturn(orderResponse(orderCode, OrderStatus.PENDING_PAYMENT));

            // when
            var result = mockMvc.perform(post("/api/orders")
                    .with(user())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                            {
                              "serviceId": "%s",
                              "inputData": "nguoidung@example.com",
                              "idempotencyKey": "idem-%s"
                            }
                            """.formatted(UUID.randomUUID(), UUID.randomUUID())));

            // then — status + shape JSON
            result.andExpect(status().isOk())
                    .andExpect(jsonPath("$.orderCode").value(orderCode))
                    .andExpect(jsonPath("$.amount").value(199000.0))
                    .andExpect(jsonPath("$.status").value("PENDING_PAYMENT"))
                    .andExpect(jsonPath("$.serviceName").value("Gia hạn bản quyền"))
                    .andExpect(jsonPath("$.couponCode").value("SAVE20K"));

            verify(orderService).create(eq(USER_ID), any());
        }

        @Test
        @DisplayName("thiếu serviceId → 400 VALIDATION kèm details chỉ đúng trường lỗi, không gọi service")
        void returns400WithFieldDetails_whenServiceIdMissing() throws Exception {
            // when
            var result = mockMvc.perform(post("/api/orders")
                    .with(user())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"inputData\":\"thieu-service-id\"}"));

            // then
            result.andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION"))
                    .andExpect(jsonPath("$.details.length()").value(1))
                    .andExpect(jsonPath("$.details[0].field").value("serviceId"));

            verify(orderService, never()).create(any(), any());
        }

        @Test
        @DisplayName("không token → chặn trước controller (403 vì SecurityConfig không cấu hình entry point trả 401)")
        void returns403_whenNoToken() throws Exception {
            // when/then
            mockMvc.perform(post("/api/orders")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"serviceId\":\"" + UUID.randomUUID() + "\"}"))
                    .andExpect(status().isForbidden());

            verify(orderService, never()).create(any(), any());
        }
    }

    @Nested
    @DisplayName(" khi XEM danh sách / chi tiết đơn (GET /api/orders) ")
    class ListAndDetail {

        @Test
        @DisplayName("phân trang: status/page/size đi đúng vào service, trả mảng JSON đúng shape")
        void returnsPagedList_whenQueryParamsGiven() throws Exception {
            // given
            String orderCode = "ORD-" + UUID.randomUUID();
            given(orderService.listByUser(eq(USER_ID), eq(OrderStatus.PAID), eq(1), eq(5)))
                    .willReturn(List.of(orderResponse(orderCode, OrderStatus.PAID)));

            // when
            var result = mockMvc.perform(get("/api/orders")
                    .with(user())
                    .param("status", "PAID")
                    .param("page", "1")
                    .param("size", "5"));

            // then
            result.andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(1))
                    .andExpect(jsonPath("$[0].orderCode").value(orderCode))
                    .andExpect(jsonPath("$[0].status").value("PAID"))
                    .andExpect(jsonPath("$[0].amount").value(199000.0));

            verify(orderService).listByUser(eq(USER_ID), eq(OrderStatus.PAID), eq(1), eq(5));
        }

        @Test
        @DisplayName("IDOR: mã đơn của người khác → 404 NOT_FOUND (không 403, không lộ sự tồn tại của đơn)")
        void returns404_whenOrderBelongsToAnotherUser() throws Exception {
            // given — service scoping theo userId: đơn của user khác → NOT_FOUND
            String someoneElsesCode = "ORD-" + UUID.randomUUID();
            given(orderService.getByCodeForUser(eq(USER_ID), eq(someoneElsesCode)))
                    .willThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found"));

            // when/then
            mockMvc.perform(get("/api/orders/{orderCode}", someoneElsesCode).with(user()))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("NOT_FOUND"));

            verify(orderService).getByCodeForUser(eq(USER_ID), eq(someoneElsesCode));
        }

        @Test
        @DisplayName("không token → 403, không gọi service")
        void returns403_whenListWithoutToken() throws Exception {
            // when/then
            mockMvc.perform(get("/api/orders"))
                    .andExpect(status().isForbidden());

            verifyNoInteractions(orderService);
        }
    }

    @Nested
    @DisplayName(" khi HUỶ đơn (POST /api/orders/{orderCode}/cancel) ")
    class CancelOrder {

        @Test
        @DisplayName("huỷ thành công → 200 + status CANCELLED")
        void returns200WithCancelledStatus_whenCancellable() throws Exception {
            // given
            String orderCode = "ORD-" + UUID.randomUUID();
            given(orderService.cancelForUser(eq(USER_ID), eq(orderCode), any()))
                    .willReturn(orderResponse(orderCode, OrderStatus.CANCELLED));

            // when/then
            mockMvc.perform(post("/api/orders/{orderCode}/cancel", orderCode)
                            .with(user())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"reason\":\"Dat nham goi\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.orderCode").value(orderCode))
                    .andExpect(jsonPath("$.status").value("CANCELLED"));

            verify(orderService).cancelForUser(eq(USER_ID), eq(orderCode), any());
        }

        @Test
        @DisplayName("đơn không còn huỷ được (service ném CONFLICT) → 409 CONFLICT")
        void returns409_whenOrderCannotBeCancelled() throws Exception {
            // given
            String orderCode = "ORD-" + UUID.randomUUID();
            given(orderService.cancelForUser(eq(USER_ID), eq(orderCode), any()))
                    .willThrow(new ResponseStatusException(HttpStatus.CONFLICT,
                            "Only PENDING_PAYMENT orders can be cancelled"));

            // when/then
            mockMvc.perform(post("/api/orders/{orderCode}/cancel", orderCode)
                            .with(user())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"reason\":\"Thu huylai\"}"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("CONFLICT"));
        }

        @Test
        @DisplayName("lý do để trống → 400 VALIDATION với trường reason")
        void returns400_whenReasonBlank() throws Exception {
            // given
            String orderCode = "ORD-" + UUID.randomUUID();

            // when/then
            mockMvc.perform(post("/api/orders/{orderCode}/cancel", orderCode)
                            .with(user())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"reason\":\"   \"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION"))
                    .andExpect(jsonPath("$.details[0].field").value("reason"));

            verify(orderService, never()).cancelForUser(any(), any(), any());
        }
    }

    @Nested
    @DisplayName(" khi HOÀN TIỀN đơn (POST /api/admin/orders/{orderCode}/refund) ")
    class RefundOrder {

        @Test
        @DisplayName("ROLE_USER → 403 (AuthorizationFilter chặn trước controller), service không bị đụng tới")
        void returns403_whenRoleUserTriesRefund() throws Exception {
            // given
            String orderCode = "ORD-" + UUID.randomUUID();

            // when/then
            mockMvc.perform(post("/api/admin/orders/{orderCode}/refund", orderCode)
                            .with(user())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"reason\":\"Khong co quyen\"}"))
                    .andExpect(status().isForbidden());

            verifyNoInteractions(adminOrderManagerService);
        }

        @Test
        @DisplayName("ROLE_ADMIN → 200 + shape JSON, refund được gọi đúng với adminUserId")
        void returns200WithOrderShape_whenAdminRefunds() throws Exception {
            // given
            String orderCode = "ORD-" + UUID.randomUUID();
            given(adminOrderManagerService.refund(eq(orderCode), eq(ADMIN_ID), any()))
                    .willReturn(orderResponse(orderCode, OrderStatus.REFUNDED));

            // when/then
            mockMvc.perform(post("/api/admin/orders/{orderCode}/refund", orderCode)
                            .with(admin())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"reason\":\"Don loi, hoan tien\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.orderCode").value(orderCode))
                    .andExpect(jsonPath("$.status").value("REFUNDED"));

            verify(adminOrderManagerService).refund(eq(orderCode), eq(ADMIN_ID), any());
        }

        @Test
        @DisplayName("không token → 403 (bị chặn ở tầng security, không tới controller)")
        void returns403_whenRefundWithoutToken() throws Exception {
            // given
            String orderCode = "ORD-" + UUID.randomUUID();

            // when/then
            mockMvc.perform(post("/api/admin/orders/{orderCode}/refund", orderCode)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"reason\":\"Khong token\"}"))
                    .andExpect(status().isForbidden());

            verifyNoInteractions(adminOrderManagerService);
        }
    }
}
