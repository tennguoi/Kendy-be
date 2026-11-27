package com.example.KendyDigital.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.example.KendyDigital.config.AppSecurityProperties;
import com.example.KendyDigital.model.user.UserAccount;
import com.example.KendyDigital.model.user.UserRole;
import com.example.KendyDigital.service.auth.AuthTokenService;
import com.example.KendyDigital.testsupport.builder.UserAccountBuilder;
import jakarta.servlet.ServletException;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * Unit test filter xác thực bearer token — KHÔNG khởi động Spring context.
 * <p>Token hợp lệ → SecurityContext có Authentication; token sai/hết hạn/session revoked
 * (đều đi qua {@code AuthTokenService.resolveUser} trả empty) → KHÔNG set auth
 * (401 do phần sau chuỗi filter trả); cookie HttpOnly dùng dự phòng khi thiếu header.</p>
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("BearerTokenAuthenticationFilter — xác thực bearer token")
class BearerTokenAuthenticationFilterTest {

    private static final String VALID_TOKEN = "valid-token";

    @Mock
    private AuthTokenService authTokenService;

    private AppSecurityProperties securityProperties;
    private BearerTokenAuthenticationFilter filter;
    private UserAccount user;

    @BeforeEach
    void setUp() {
        securityProperties = new AppSecurityProperties(); // enableHttpOnlyCookie = true mặc định
        filter = new BearerTokenAuthenticationFilter(authTokenService, securityProperties);
        user = UserAccountBuilder.aUser().withId(7L).withRole(UserRole.USER).build();
        SecurityContextHolder.clearContext();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private record Call(MockHttpServletResponse response, MockFilterChain chain) {
        boolean passedThrough() {
            return chain.getRequest() != null;
        }
    }

    private Call call(MockHttpServletRequest request) throws ServletException, IOException {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        return new Call(response, chain);
    }

    private MockHttpServletRequest requestWithBearerToken(String token) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/me");
        request.addHeader("Authorization", "Bearer " + token);
        return request;
    }

    private Authentication currentAuthentication() {
        return SecurityContextHolder.getContext().getAuthentication();
    }

    @Nested
    @DisplayName(" khi token hợp lệ ")
    class ValidToken {

        @Test
        @DisplayName("header Authorization Bearer → SecurityContext có Authentication với principal/role đúng")
        void setsAuthentication_fromBearerHeader() throws Exception {
            // given
            given(authTokenService.resolveUser(VALID_TOKEN)).willReturn(Optional.of(user));

            // when
            Call result = call(requestWithBearerToken(VALID_TOKEN));

            // then
            Authentication authentication = currentAuthentication();
            assertThat(authentication).isInstanceOf(UsernamePasswordAuthenticationToken.class);
            assertThat(authentication.isAuthenticated()).isTrue();
            assertThat(authentication.getPrincipal()).isInstanceOfSatisfying(AuthenticatedUser.class,
                    principal -> {
                        assertThat(principal.userId()).isEqualTo(7L);
                        assertThat(principal.email()).isEqualTo(user.getEmail());
                        assertThat(principal.role()).isEqualTo(UserRole.USER);
                    });
            assertThat(authentication.getAuthorities())
                    .extracting(GrantedAuthority::getAuthority)
                    .containsExactly("ROLE_USER");
            assertThat(authentication.getCredentials()).isEqualTo(VALID_TOKEN);
            assertThat(result.passedThrough()).isTrue();
        }

        @Test
        @DisplayName("cookie access_token (HttpOnly) được dùng khi thiếu header")
        void usesCookie_whenHeaderMissing() throws Exception {
            // given
            given(authTokenService.resolveUser("cookie-token")).willReturn(Optional.of(user));
            MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/me");
            request.setCookies(new jakarta.servlet.http.Cookie("access_token", "cookie-token"));

            // when
            call(request);

            // then
            assertThat(currentAuthentication()).isNotNull();
            assertThat(currentAuthentication().getPrincipal())
                    .isInstanceOfSatisfying(AuthenticatedUser.class, p -> assertThat(p.userId()).isEqualTo(7L));
        }

        @Test
        @DisplayName("header được ưu tiên hơn cookie khi cả hai tồn tại")
        void headerTakesPrecedence_overCookie() throws Exception {
            // given — header và cookie mang token khác nhau
            given(authTokenService.resolveUser("header-token")).willReturn(Optional.of(user));
            MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/me");
            request.addHeader("Authorization", "Bearer header-token");
            request.setCookies(new jakarta.servlet.http.Cookie("access_token", "cookie-token"));

            // when
            call(request);

            // then — auth được tạo từ token của header
            assertThat(currentAuthentication()).isNotNull();
            assertThat(currentAuthentication().getCredentials()).isEqualTo("header-token");
            verify(authTokenService, never()).resolveUser("cookie-token");
        }

        @Test
        @DisplayName("đã có Authentication trong SecurityContext → không resolve lại token")
        void keepsExistingAuthentication_withoutResolvingToken() throws Exception {
            // given — request đã được xác thực trước đó trong cùng chuỗi
            UsernamePasswordAuthenticationToken existing = new UsernamePasswordAuthenticationToken(
                    new AuthenticatedUser(1L, "admin@test.local", UserRole.ADMIN), "n/a",
                    List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
            SecurityContextHolder.getContext().setAuthentication(existing);

            // when
            call(requestWithBearerToken(VALID_TOKEN));

            // then — filter không đụng vào auth đã có
            verify(authTokenService, never()).resolveUser(anyString());
            assertThat(currentAuthentication()).isSameAs(existing);
        }
    }

    @Nested
    @DisplayName(" khi token không hợp lệ ")
    class InvalidToken {

        @ParameterizedTest(name = "[{index}] token \"{0}\" → không set authentication")
        @ValueSource(strings = {"expired-token", "revoked-session-token", "tampered-token", "unknown-token"})
        @DisplayName("token sai/hết hạn/session revoked → resolveUser trả empty → không set auth (401 do phía sau)")
        void setsNoAuthentication_whenTokenRejected(String token) throws Exception {
            // given — resolveUser trả empty cho token hết hạn/revoked/sai
            given(authTokenService.resolveUser(token)).willReturn(Optional.empty());

            // when
            Call result = call(requestWithBearerToken(token));

            // then — không có authentication nhưng request vẫn đi tiếp (401 trả ở phía sau)
            assertThat(currentAuthentication()).isNull();
            assertThat(result.passedThrough()).isTrue();
        }

        @Test
        @DisplayName("cookie bị bỏ qua khi enableHttpOnlyCookie=false")
        void ignoresCookie_whenHttpOnlyCookieDisabled() throws Exception {
            // given — tắt cookie rồi tạo lại filter (filter đọc cấu hình lúc construct)
            securityProperties.setEnableHttpOnlyCookie(false);
            filter = new BearerTokenAuthenticationFilter(authTokenService, securityProperties);
            MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/me");
            request.setCookies(new jakarta.servlet.http.Cookie("access_token", VALID_TOKEN));

            // when
            call(request);

            // then
            verify(authTokenService, never()).resolveUser(anyString());
            assertThat(currentAuthentication()).isNull();
        }

        @Test
        @DisplayName("không có token nào (header/cookie) → không set auth, request vẫn đi tiếp")
        void passesThrough_whenNoTokenPresent() throws Exception {
            // when
            Call result = call(new MockHttpServletRequest("GET", "/api/me"));

            // then
            verify(authTokenService, never()).resolveUser(anyString());
            assertThat(currentAuthentication()).isNull();
            assertThat(result.passedThrough()).isTrue();
        }
    }
}
