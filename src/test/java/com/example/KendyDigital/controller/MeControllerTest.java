package com.example.KendyDigital.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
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
import com.example.KendyDigital.dto.auth.response.AuthSessionResponse;
import com.example.KendyDigital.dto.auth.response.AuthUserResponse;
import com.example.KendyDigital.model.user.UserRole;
import com.example.KendyDigital.model.user.UserStatus;
import com.example.KendyDigital.security.ApiKeyAuthenticationFilter;
import com.example.KendyDigital.security.BearerTokenAuthenticationFilter;
import com.example.KendyDigital.security.OAuth2AuthenticationFailureHandler;
import com.example.KendyDigital.security.OAuth2AuthenticationSuccessHandler;
import com.example.KendyDigital.service.auth.AuthTokenService;
import com.example.KendyDigital.service.security.UserSecurityService;
import com.example.KendyDigital.service.user_management.UserProfileService;
import com.example.KendyDigital.testsupport.web.WebMvcSliceSupport;

/**
 * Slice test MeController — hồ sơ cá nhân, đổi mật khẩu, danh sách phiên đăng nhập.
 * Toàn bộ endpoint của controller này là {@code /api/me/**} (scoped theo userId), KHÔNG có
 * endpoint {@code /api/admin/**} — nên ở đây không có case "role thường gọi endpoint admin".
 *
 * <p>Lưu ý hành vi thật đã kiểm chứng: không token bị entry point mặc định
 * {@code Http403ForbiddenEntryPoint} chặn bằng 403 (SecurityConfig không cấu hình cơ chế
 * xác thực nào nên không có 401 ở tầng security).</p>
 */
@WebMvcTest(MeController.class)
@Import({ApiExceptionHandler.class, SecurityConfig.class, WebMvcSliceSupport.OAuth2ClientTestConfig.class})
@EnableConfigurationProperties(AppSecurityProperties.class)
class MeControllerTest {

    private static final Long USER_ID = 42L;
    private static final String USER_EMAIL = "user-42@example.com";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private UserProfileService userProfileService;
    @MockitoBean
    private UserSecurityService userSecurityService;
    @MockitoBean
    private AuthTokenService authTokenService;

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
        return WebMvcSliceSupport.authenticatedUser(USER_ID, USER_EMAIL, UserRole.USER);
    }

    private static AuthUserResponse authUserResponse() {
        return new AuthUserResponse(
                UUID.randomUUID(), "Nguyen Van A", USER_EMAIL, "0901234567",
                UserRole.USER, UserStatus.ACTIVE, new BigDecimal("250000.00"),
                false, Instant.now(), null, null, "vi", true);
    }

    @Nested
    @DisplayName(" khi XEM hồ sơ (GET /api/me) ")
    class GetProfile {

        @Test
        @DisplayName("có token hợp lệ → 200 + shape JSON đúng user của principal, không lộ passwordHash")
        void returns200WithProfileShape_whenTokenValid() throws Exception {
            // given
            given(userProfileService.getProfile(USER_ID)).willReturn(authUserResponse());

            // when
            var result = mockMvc.perform(get("/api/me").with(user()));

            // then — shape JSON
            result.andExpect(status().isOk())
                    .andExpect(jsonPath("$.id").exists())
                    .andExpect(jsonPath("$.email").value(USER_EMAIL))
                    .andExpect(jsonPath("$.role").value("USER"))
                    .andExpect(jsonPath("$.status").value("ACTIVE"))
                    .andExpect(jsonPath("$.balance").value(250000.0))
                    .andExpect(jsonPath("$.passwordHash").doesNotExist());

            verify(userProfileService).getProfile(USER_ID);
        }

        @Test
        @DisplayName("không token → chặn ở tầng security (403), không gọi service")
        void returns403_whenNoToken() throws Exception {
            // when/then
            mockMvc.perform(get("/api/me"))
                    .andExpect(status().isForbidden());

            verify(userProfileService, org.mockito.Mockito.never()).getProfile(any());
        }
    }

    @Nested
    @DisplayName(" khi ĐỔI MẬT KHẨU (POST /api/me/change-password) ")
    class ChangePassword {

        @Test
        @DisplayName("đổi thành công → 200 trả hồ sơ đã cập nhật")
        void returns200_whenCurrentPasswordCorrect() throws Exception {
            // given
            given(userProfileService.changePassword(eq(USER_ID), any()))
                    .willReturn(authUserResponse());

            // when/then
            mockMvc.perform(post("/api/me/change-password")
                            .with(user())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"currentPassword":"OldPass1234","newPassword":"NewPass5678"}
                                    """))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.email").value(USER_EMAIL));

            verify(userProfileService).changePassword(eq(USER_ID), any());
        }

        @Test
        @DisplayName("sai mật khẩu hiện tại (service ném 'Current password is incorrect') → 401 AUTH_OLD_PASSWORD_INCORRECT")
        void returns401WithOldPasswordCode_whenCurrentPasswordWrong() throws Exception {
            // given — controller không tự kiểm tra mật khẩu; service là nơi ném lỗi
            given(userProfileService.changePassword(eq(USER_ID), any()))
                    .willThrow(new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Current password is incorrect"));

            // when/then — ApiExceptionHandler map reason này sang AUTH_OLD_PASSWORD_INCORRECT, giữ status 401
            mockMvc.perform(post("/api/me/change-password")
                            .with(user())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"currentPassword":"SaiMatKhau1","newPassword":"NewPass5678"}
                                    """))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("AUTH_OLD_PASSWORD_INCORRECT"));
        }

        @Test
        @DisplayName("mật khẩu mới dưới 8 ký tự → 400 VALIDATION với trường newPassword")
        void returns400_whenNewPasswordTooShort() throws Exception {
            // when/then
            mockMvc.perform(post("/api/me/change-password")
                            .with(user())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"currentPassword\":\"OldPass1234\",\"newPassword\":\"123\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION"))
                    .andExpect(jsonPath("$.details[0].field").value("newPassword"));

            verify(userProfileService, org.mockito.Mockito.never()).changePassword(any(), any());
        }
    }

    @Nested
    @DisplayName(" khi XEM PHIÊN ĐĂNG NHẬP (GET /api/me/sessions) ")
    class Sessions {

        @Test
        @DisplayName("có token → 200 + mảng phiên, page/size đi đúng vào service")
        void returns200WithSessionList_whenTokenValid() throws Exception {
            // given
            UUID sessionId = UUID.randomUUID();
            given(userSecurityService.sessions(USER_ID, 1, 5))
                    .willReturn(List.of(new AuthSessionResponse(
                            sessionId, UUID.randomUUID(),
                            Instant.now().plus(java.time.Duration.ofDays(7)),
                            null, Instant.now(), Instant.now())));

            // when
            var result = mockMvc.perform(get("/api/me/sessions")
                    .with(user())
                    .param("page", "1")
                    .param("size", "5"));

            // then
            result.andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(1))
                    .andExpect(jsonPath("$[0].id").value(sessionId.toString()))
                    .andExpect(jsonPath("$[0].userId").exists())
                    .andExpect(jsonPath("$[0].expiresAt").exists());

            verify(userSecurityService).sessions(USER_ID, 1, 5);
        }

        @Test
        @DisplayName("không token → 403, không gọi service")
        void returns403_whenSessionsWithoutToken() throws Exception {
            // when/then
            mockMvc.perform(get("/api/me/sessions"))
                    .andExpect(status().isForbidden());

            verify(userSecurityService, org.mockito.Mockito.never()).sessions(any(), org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyInt());
        }
    }
}
