package com.example.KendyDigital.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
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
import com.example.KendyDigital.common.ClientIpResolver;
import com.example.KendyDigital.common.IpBanFilter;
import com.example.KendyDigital.common.MaintenanceModeFilter;
import com.example.KendyDigital.common.RateLimitFilter;
import com.example.KendyDigital.common.RequestIdFilter;
import com.example.KendyDigital.common.SecurityHeadersFilter;
import com.example.KendyDigital.common.SecurityResponseSignalFilter;
import com.example.KendyDigital.common.ServerTimeFilter;
import com.example.KendyDigital.config.AppOAuth2Properties;
import com.example.KendyDigital.config.AppSecurityProperties;
import com.example.KendyDigital.config.SecurityConfig;
import com.example.KendyDigital.dto.auth.response.AuthTokenResponse;
import com.example.KendyDigital.dto.auth.response.AuthUserResponse;
import com.example.KendyDigital.dto.auth.response.SecurityTokenResponse;
import com.example.KendyDigital.model.user.UserRole;
import com.example.KendyDigital.model.user.UserStatus;
import com.example.KendyDigital.security.ApiKeyAuthenticationFilter;
import com.example.KendyDigital.security.BearerTokenAuthenticationFilter;
import com.example.KendyDigital.security.OAuth2AuthenticationFailureHandler;
import com.example.KendyDigital.security.OAuth2AuthenticationSuccessHandler;
import com.example.KendyDigital.service.auth.AuthService;
import com.example.KendyDigital.service.security.UserSecurityService;
import com.example.KendyDigital.service.security.monitor.CaptchaService;
import com.example.KendyDigital.testsupport.web.WebMvcSliceSupport;

/**
 * Slice test AuthController — các endpoint công khai phải không bị chặn 401/403,
 * endpoint cần đăng nhập phải bị chặn khi không token, và response KHÔNG được lộ hash mật khẩu.
 *
 * <p>Lưu ý hành vi thật đã kiểm chứng: controller trả 200 (không có @ResponseStatus(CREATED));
 * request không token bị entry point mặc định {@code Http403ForbiddenEntryPoint} chặn bằng 403.</p>
 */
@WebMvcTest(AuthController.class)
@Import({ApiExceptionHandler.class, SecurityConfig.class, WebMvcSliceSupport.OAuth2ClientTestConfig.class})
@EnableConfigurationProperties({AppSecurityProperties.class, AppOAuth2Properties.class})
class AuthControllerTest {

    private static final Long USER_ID = 42L;

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AuthService authService;
    @MockitoBean
    private UserSecurityService userSecurityService;
    @MockitoBean
    private CaptchaService captchaService;
    @MockitoBean
    private ClientIpResolver clientIpResolver;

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

    private static AuthUserResponse authUserResponse(String email) {
        return new AuthUserResponse(
                UUID.randomUUID(), "Nguyen Van A", email, "0901234567",
                UserRole.USER, UserStatus.ACTIVE, new BigDecimal("0.00"),
                false, Instant.now(), null, null, "vi", true);
    }

    @Nested
    @DisplayName(" khi ĐĂNG KÝ (POST /api/auth/register) ")
    class Register {

        @Test
        @DisplayName("endpoint công khai, không token vẫn vào được → 200 + shape JSON, không bao giờ lộ passwordHash")
        void returns200WithoutPasswordHash_whenRegisterValid() throws Exception {
            // given
            String email = "new-user-" + UUID.randomUUID() + "@example.com";
            given(authService.register(any(), nullable(String.class))).willReturn(authUserResponse(email));

            // when
            var result = mockMvc.perform(post("/api/auth/register")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                            {
                              "name": "Nguyen Van B",
                              "email": "%s",
                              "password": "Sup3rSecr3t!"
                            }
                            """.formatted(email)));

            // then — shape JSON + không lộ field nhạy cảm
            result.andExpect(status().isOk())
                    .andExpect(jsonPath("$.email").value(email))
                    .andExpect(jsonPath("$.role").value("USER"))
                    .andExpect(jsonPath("$.status").value("ACTIVE"))
                    .andExpect(jsonPath("$.passwordHash").doesNotExist());

            verify(authService).register(any(), nullable(String.class));
        }

        @Test
        @DisplayName("email sai định dạng + mật khẩu dưới 8 ký tự → 400 VALIDATION, details đủ 2 trường")
        void returns400WithBothFieldErrors_whenEmailAndPasswordInvalid() throws Exception {
            // when
            var result = mockMvc.perform(post("/api/auth/register")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"name\":\"Test\",\"email\":\"khong-phai-email\",\"password\":\"123\"}"));

            // then
            result.andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION"))
                    .andExpect(jsonPath("$.details.length()").value(2))
                    .andExpect(mvcResult -> {
                        String body = mvcResult.getResponse().getContentAsString(StandardCharsets.UTF_8);
                        assertThat(body).contains("\"field\":\"email\"").contains("\"field\":\"password\"");
                    });

            verify(authService, never()).register(any(), nullable(String.class));
        }

        @Test
        @DisplayName("email đã tồn tại (service ném CONFLICT 'Email already exists') → 409 AUTH_EMAIL_EXISTS")
        void returns409_whenEmailAlreadyExists() throws Exception {
            // given
            String email = "taken-" + UUID.randomUUID() + "@example.com";
            given(authService.register(any(), nullable(String.class)))
                    .willThrow(new ResponseStatusException(HttpStatus.CONFLICT, "Email already exists"));

            // when/then
            mockMvc.perform(post("/api/auth/register")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"name":"Nguyen Van C","email":"%s","password":"Sup3rSecr3t!"}
                                    """.formatted(email)))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("AUTH_EMAIL_EXISTS"));
        }
    }

    @Nested
    @DisplayName(" khi ĐĂNG NHẬP (POST /api/auth/login) ")
    class Login {

        @Test
        @DisplayName("đăng nhập đúng → 200 trả accessToken và thông tin user")
        void returns200WithAccessToken_whenCredentialsValid() throws Exception {
            // given
            String email = "login-" + UUID.randomUUID() + "@example.com";
            given(authService.login(any(), nullable(String.class), any()))
                    .willReturn(new AuthTokenResponse(
                            "jwt-" + UUID.randomUUID(), Instant.now().plus(java.time.Duration.ofMinutes(30)),
                            authUserResponse(email)));

            // when
            var result = mockMvc.perform(post("/api/auth/login")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                            {"email":"%s","password":"Sup3rSecr3t!"}
                            """.formatted(email)));

            // then
            result.andExpect(status().isOk())
                    .andExpect(jsonPath("$.accessToken").isNotEmpty())
                    .andExpect(jsonPath("$.expiresAt").exists())
                    .andExpect(jsonPath("$.user.email").value(email));
        }

        @Test
        @DisplayName("sai email/mật khẩu (service ném 'Invalid credentials') → 401 AUTH_INVALID_CREDENTIALS")
        void returns401_whenCredentialsWrong() throws Exception {
            // given
            given(authService.login(any(), nullable(String.class), any()))
                    .willThrow(new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid credentials"));

            // when/then
            mockMvc.perform(post("/api/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"email\":\"login@example.com\",\"password\":\"WrongPass123\"}"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("AUTH_INVALID_CREDENTIALS"));
        }

        @Test
        @DisplayName("thiếu mật khẩu → 400 VALIDATION, không gọi service")
        void returns400_whenPasswordMissing() throws Exception {
            // when/then
            mockMvc.perform(post("/api/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"email\":\"login@example.com\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION"))
                    .andExpect(jsonPath("$.details[0].field").value("password"));

            verify(authService, never()).login(any(), nullable(String.class), any());
        }
    }

    @Nested
    @DisplayName(" các endpoint CÔNG KHAI khác ")
    class PublicEndpoints {

        @Test
        @DisplayName("forgot-password không token → 200 (permitAll, tuyệt đối không 401/403)")
        void returns200_whenForgotPasswordWithoutToken() throws Exception {
            // given
            given(userSecurityService.forgotPassword(any())).willReturn(new SecurityTokenResponse(
                    "Neu email ton tai, lien ket dat lai mat khau da duoc gui.",
                    Instant.now().plus(java.time.Duration.ofMinutes(15)), null));

            // when/then
            mockMvc.perform(post("/api/auth/forgot-password")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"email\":\"forgot-" + UUID.randomUUID() + "@example.com\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.message").isNotEmpty());
        }

        @Test
        @DisplayName("verify-email không token → 200 (permitAll)")
        void returns200_whenVerifyEmailWithoutToken() throws Exception {
            // given
            given(userSecurityService.verifyEmail(any())).willReturn(authUserResponse("verify@example.com"));

            // when/then
            mockMvc.perform(post("/api/auth/verify-email")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"token\":\"verify-token-" + UUID.randomUUID() + "\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.email").value("verify@example.com"));
        }
    }

    @Nested
    @DisplayName(" các endpoint CẦN ĐĂNG NHẬP ")
    class ProtectedEndpoints {

        @Test
        @DisplayName("logout không token → bị chặn ở tầng security (403; 401 của controller chỉ chạy khi đã qua security)")
        void returns403_whenLogoutWithoutToken() throws Exception {
            // when/then
            mockMvc.perform(post("/api/auth/logout"))
                    .andExpect(status().isForbidden());

            verify(authService, never()).logout(any(), any());
        }

        @Test
        @DisplayName("GET /api/auth/me với token hợp lệ → 200 trả đúng userId/email/role của principal")
        void returns200WithPrincipalShape_whenMeWithToken() throws Exception {
            // when
            var result = mockMvc.perform(get("/api/auth/me").with(user()));

            // then — AuthenticatedUser(userId, email, role)
            result.andExpect(status().isOk())
                    .andExpect(jsonPath("$.userId").value(42))
                    .andExpect(jsonPath("$.email").value("user-42@example.com"))
                    .andExpect(jsonPath("$.role").value("USER"));
        }
    }
}
