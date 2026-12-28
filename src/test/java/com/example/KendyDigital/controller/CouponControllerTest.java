package com.example.KendyDigital.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
import com.example.KendyDigital.dto.coupon.response.CouponResponse;
import com.example.KendyDigital.dto.coupon.response.CouponValidationResponse;
import com.example.KendyDigital.model.coupon.CouponStatus;
import com.example.KendyDigital.model.coupon.CouponType;
import com.example.KendyDigital.model.user.UserRole;
import com.example.KendyDigital.security.ApiKeyAuthenticationFilter;
import com.example.KendyDigital.security.BearerTokenAuthenticationFilter;
import com.example.KendyDigital.security.OAuth2AuthenticationFailureHandler;
import com.example.KendyDigital.security.OAuth2AuthenticationSuccessHandler;
import com.example.KendyDigital.service.product_inventory.CouponService;
import com.example.KendyDigital.testsupport.web.WebMvcSliceSupport;

/**
 * Slice test CouponController — validate coupon phía user và CRUD coupon phía admin.
 *
 * <p>Lưu ý hành vi thật (đọc code {@code CouponServiceImpl} + {@code ApiExceptionHandler}):
 * coupon hết hạn ném {@code CONFLICT "Coupon has expired"} → HTTP 409 (không phải 400/410);
 * và reason chứa "EXPIRED" bị {@code resolveErrorCode} khớp rule AUTH_TOKEN_EXPIRED
 * (đứng TRƯỚC các rule COUPON_*) nên code trả về là AUTH_TOKEN_EXPIRED — test cố tình
 * chốt hành vi này để sửa handler thì test báo lỗi ngay.</p>
 */
@WebMvcTest(CouponController.class)
@Import({ApiExceptionHandler.class, SecurityConfig.class, WebMvcSliceSupport.OAuth2ClientTestConfig.class})
@EnableConfigurationProperties(AppSecurityProperties.class)
class CouponControllerTest {

    private static final Long USER_ID = 42L;
    private static final Long ADMIN_ID = 7L;

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private CouponService couponService;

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

    @BeforeEach
    void letMockedFiltersPassThrough() throws Exception {
        WebMvcSliceSupport.passThroughFilters(bearerTokenAuthenticationFilter, apiKeyAuthenticationFilter,
                requestIdFilter, rateLimitFilter, maintenanceModeFilter, serverTimeFilter,
                securityHeadersFilter, ipBanFilter, attackPatternFilter, securityResponseSignalFilter);
    }

    private static RequestPostProcessor user() {
        return WebMvcSliceSupport.authenticatedUser(USER_ID, "user-42@example.com", UserRole.USER);
    }

    private static RequestPostProcessor admin() {
        return WebMvcSliceSupport.authenticatedUser(ADMIN_ID, "admin-7@example.com", UserRole.ADMIN);
    }

    private static CouponValidationResponse validResponse(String couponCode) {
        return new CouponValidationResponse(
                true, couponCode, "Ap dung thanh cong",
                new BigDecimal("199000.00"), new BigDecimal("19900.00"), new BigDecimal("179100.00"));
    }

    private static CouponResponse couponResponse(String code) {
        return new CouponResponse(
                UUID.randomUUID(), code, "Khuyen mai mua he", CouponType.PERCENT, new BigDecimal("10"),
                new BigDecimal("50000.00"), new BigDecimal("100000.00"), 100, 1, 0,
                Instant.now().minus(java.time.Duration.ofDays(1)),
                Instant.now().plus(java.time.Duration.ofDays(30)),
                CouponStatus.ACTIVE, UUID.randomUUID(), "Gia hạn bản quyền", null, Instant.now(), 0L);
    }

    @Nested
    @DisplayName(" khi KIỂM TRA coupon (POST /api/coupons/validate) ")
    class Validate {

        @Test
        @DisplayName("coupon hợp lệ → 200 + shape JSON (valid, discountAmount, payableAmount)")
        void returns200WithDiscountShape_whenCouponValid() throws Exception {
            // given
            String couponCode = "SAVE-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
            given(couponService.validate(eq(USER_ID), any()))
                    .willReturn(validResponse(couponCode));

            // when
            var result = mockMvc.perform(post("/api/coupons/validate")
                    .with(user())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                            {"serviceId":"%s","couponCode":"%s"}
                            """.formatted(UUID.randomUUID(), couponCode)));

            // then
            result.andExpect(status().isOk())
                    .andExpect(jsonPath("$.valid").value(true))
                    .andExpect(jsonPath("$.couponCode").value(couponCode))
                    .andExpect(jsonPath("$.discountAmount").value(19900.0))
                    .andExpect(jsonPath("$.payableAmount").value(179100.0));

            verify(couponService).validate(eq(USER_ID), any());
        }

        @Test
        @DisplayName("coupon hết hạn (service ném CONFLICT 'Coupon has expired') → 409; code bị map thành AUTH_TOKEN_EXPIRED do rule EXPIRED đứng trước rule COUPON trong ApiExceptionHandler")
        void returns409_whenCouponExpired() throws Exception {
            // given — hành vi thật của CouponServiceImpl với coupon quá hạn
            given(couponService.validate(eq(USER_ID), any()))
                    .willThrow(new ResponseStatusException(HttpStatus.CONFLICT, "Coupon has expired"));

            // when/then
            mockMvc.perform(post("/api/coupons/validate")
                            .with(user())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"serviceId\":\"" + UUID.randomUUID() + "\",\"couponCode\":\"EXPIRED10\"}"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("AUTH_TOKEN_EXPIRED"));
        }

        @Test
        @DisplayName("couponCode để trống → 400 VALIDATION với trường couponCode")
        void returns400_whenCouponCodeBlank() throws Exception {
            // when/then
            mockMvc.perform(post("/api/coupons/validate")
                            .with(user())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"serviceId\":\"" + UUID.randomUUID() + "\",\"couponCode\":\"\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION"))
                    .andExpect(jsonPath("$.details[0].field").value("couponCode"));

            verify(couponService, never()).validate(any(), any());
        }

        @Test
        @DisplayName("không token → 403 (endpoint thuộc /api/** authenticated)")
        void returns403_whenValidateWithoutToken() throws Exception {
            // when/then
            mockMvc.perform(post("/api/coupons/validate")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"serviceId\":\"" + UUID.randomUUID() + "\",\"couponCode\":\"SAVE10\"}"))
                    .andExpect(status().isForbidden());

            verifyNoInteractions(couponService);
        }
    }

    @Nested
    @DisplayName(" khi TẠO coupon (POST /api/admin/coupons) ")
    class AdminCreate {

        @Test
        @DisplayName("ROLE_USER → 403, service không bị đụng tới")
        void returns403_whenRoleUserCreatesCoupon() throws Exception {
            // when/then
            mockMvc.perform(post("/api/admin/coupons")
                            .with(user())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"code":"USERTRY10","name":"Coupon","type":"PERCENT","value":10}
                                    """))
                    .andExpect(status().isForbidden());

            verifyNoInteractions(couponService);
        }

        @Test
        @DisplayName("ROLE_ADMIN → 200 + shape JSON (controller không có @ResponseStatus(CREATED) nên là 200)")
        void returns200WithCouponShape_whenAdminCreates() throws Exception {
            // given
            String code = "ADMIN-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
            given(couponService.create(eq(ADMIN_ID), any())).willReturn(couponResponse(code));

            // when/then
            mockMvc.perform(post("/api/admin/coupons")
                            .with(admin())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"code":"%s","name":"Khuyen mai mua he","type":"PERCENT","value":10}
                                    """.formatted(code)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(code))
                    .andExpect(jsonPath("$.type").value("PERCENT"))
                    .andExpect(jsonPath("$.status").value("ACTIVE"));

            verify(couponService).create(eq(ADMIN_ID), any());
        }

        @Test
        @DisplayName("code trùng (service ném CONFLICT 'Coupon code already exists') → 409 DATA_UNIQUE_CONSTRAINT")
        void returns409_whenCouponCodeDuplicated() throws Exception {
            // given — hành vi thật của CouponServiceImpl khi UNIQUE constraint vi phạm
            given(couponService.create(eq(ADMIN_ID), any()))
                    .willThrow(new ResponseStatusException(HttpStatus.CONFLICT, "Coupon code already exists"));

            // when/then
            mockMvc.perform(post("/api/admin/coupons")
                            .with(admin())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"code\":\"TRUNG10\",\"name\":\"Trung ma\",\"type\":\"PERCENT\",\"value\":10}"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("DATA_UNIQUE_CONSTRAINT"));
        }

        @Test
        @DisplayName("value <= 0 → 400 VALIDATION (vi phạm @DecimalMin(0.01))")
        void returns400_whenValueBelowMinimum() throws Exception {
            // when/then
            mockMvc.perform(post("/api/admin/coupons")
                            .with(admin())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"code\":\"ZERO10\",\"name\":\"Gia tri loi\",\"type\":\"PERCENT\",\"value\":0}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION"))
                    .andExpect(jsonPath("$.details[0].field").value("value"));

            verify(couponService, never()).create(any(), any());
        }
    }
}
