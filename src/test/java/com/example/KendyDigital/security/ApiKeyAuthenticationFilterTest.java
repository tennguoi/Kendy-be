package com.example.KendyDigital.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.example.KendyDigital.model.user.UserAccount;
import com.example.KendyDigital.model.user.UserRole;
import com.example.KendyDigital.service.security.UserSecurityService;
import com.example.KendyDigital.testsupport.builder.UserAccountBuilder;
import jakarta.servlet.ServletException;
import java.io.IOException;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * Unit test filter xác thực API key — KHÔNG khởi động Spring context.
 * <p>Key hợp lệ + scope đủ → auth với ROLE_ + SCOPE_; key không tồn tại/revoked
 * (resolveApiKey trả empty) → không set auth; thiếu scope hoặc gọi /api/admin/** → 403.</p>
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("ApiKeyAuthenticationFilter — xác thực API key")
class ApiKeyAuthenticationFilterTest {

    private static final String KEY = "kd_live_test_key";
    private static final String API_KEY_HEADER = "X-Api-Key";

    @Mock
    private UserSecurityService userSecurityService;

    private ApiKeyAuthenticationFilter filter;
    private UserAccount user;

    @BeforeEach
    void setUp() {
        filter = new ApiKeyAuthenticationFilter(userSecurityService);
        user = UserAccountBuilder.aUser().withId(9L).withRole(UserRole.USER).build();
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

    private MockHttpServletRequest requestWithKey(String method, String path) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        request.addHeader(API_KEY_HEADER, KEY);
        return request;
    }

    private Authentication currentAuthentication() {
        return SecurityContextHolder.getContext().getAuthentication();
    }

    @Nested
    @DisplayName(" khi API key hợp lệ ")
    class ValidKey {

        @Test
        @DisplayName("auth được set với authority ROLE_USER + SCOPE_orders_read")
        void setsAuthentication_withRoleAndScopeAuthorities() throws Exception {
            // given — key có đúng scope orders:read
            given(userSecurityService.resolveApiKey(KEY))
                    .willReturn(Optional.of(new ResolvedApiKey(user, Set.of("orders:read"))));

            // when
            Call result = call(requestWithKey("GET", "/api/orders/ORD-1"));

            // then
            Authentication authentication = currentAuthentication();
            assertThat(authentication).isNotNull();
            assertThat(authentication.getPrincipal()).isInstanceOfSatisfying(AuthenticatedUser.class,
                    principal -> {
                        assertThat(principal.userId()).isEqualTo(9L);
                        assertThat(principal.role()).isEqualTo(UserRole.USER);
                    });
            assertThat(authentication.getAuthorities())
                    .extracting(GrantedAuthority::getAuthority)
                    .contains("ROLE_USER", "SCOPE_orders_read");
            assertThat(authentication.getCredentials()).isEqualTo(KEY);
            assertThat(result.passedThrough()).isTrue();
        }

        @Test
        @DisplayName("scope \"*\" (toàn quyền) cho qua mọi path/method")
        void grantsAuthentication_whenKeyHasWildcardScope() throws Exception {
            // given
            given(userSecurityService.resolveApiKey(KEY))
                    .willReturn(Optional.of(new ResolvedApiKey(user, Set.of("*"))));

            // when
            Call result = call(requestWithKey("POST", "/api/wallet"));

            // then
            assertThat(currentAuthentication()).isNotNull();
            assertThat(result.passedThrough()).isTrue();
        }

        @ParameterizedTest(name = "[{index}] {0} {1} cần scope {2}")
        @CsvSource({
                "GET,  /api/orders/ORD-1, orders:read",
                "POST, /api/orders, orders:write",
                "GET,  /api/wallet, wallet:read",
                "POST, /api/wallet, wallet:write",
                "GET,  /api/deposits, deposits:read",
                "GET,  /api/tickets, tickets:read",
                "GET,  /api/me/credentials, credentials:read",
                "GET,  /api/me, profile:read",
                "GET,  /api/services, api:access"
        })
        @DisplayName("scope yêu cầu được suy ra đúng theo path + method")
        void grantsAuthentication_whenKeyHasExactRequiredScope(String method, String path, String scope)
                throws Exception {
            // given — key chỉ có đúng 1 scope: chỉ đủ khi filter suy ra đúng scope này
            given(userSecurityService.resolveApiKey(KEY))
                    .willReturn(Optional.of(new ResolvedApiKey(user, Set.of(scope))));

            // when
            Call result = call(requestWithKey(method, path));

            // then — auth được set với authority SCOPE_<scope>
            Authentication authentication = currentAuthentication();
            assertThat(authentication).as("path %s %s cần scope %s", method, path, scope).isNotNull();
            assertThat(authentication.getAuthorities())
                    .extracting(GrantedAuthority::getAuthority)
                    .contains("SCOPE_" + scope.replace(':', '_'));
            assertThat(result.passedThrough()).isTrue();
        }
    }

    @Nested
    @DisplayName(" khi API key không hợp lệ hoặc bị từ chối ")
    class RejectedKey {

        @Test
        @DisplayName("key không tồn tại/revoked → không set auth, request vẫn đi tiếp (401 phía sau)")
        void setsNoAuthentication_whenKeyUnknownOrRevoked() throws Exception {
            // given — resolveApiKey trả empty (không tìm thấy hoặc đã revoked)
            given(userSecurityService.resolveApiKey(KEY)).willReturn(Optional.empty());

            // when
            Call result = call(requestWithKey("GET", "/api/orders"));

            // then
            assertThat(currentAuthentication()).isNull();
            assertThat(result.passedThrough()).isTrue();
        }

        @Test
        @DisplayName("key có scope orders:read nhưng POST /api/orders cần orders:write → 403, dừng chain")
        void returns403_whenScopeMissing() throws Exception {
            // given
            given(userSecurityService.resolveApiKey(KEY))
                    .willReturn(Optional.of(new ResolvedApiKey(user, Set.of("orders:read"))));

            // when
            Call result = call(requestWithKey("POST", "/api/orders"));

            // then
            assertThat(result.response().getStatus()).isEqualTo(HttpStatus.FORBIDDEN.value());
            assertThat(result.response().getContentAsString()).contains("scope");
            assertThat(result.passedThrough()).isFalse();
            assertThat(currentAuthentication()).isNull();
        }

        @Test
        @DisplayName("/api/admin/** luôn bị chặn với API key bất chấp scope (kể cả \"*\")")
        void returns403_forAdminPaths_regardlessOfScope() throws Exception {
            // given — key toàn quyền cũng không được vào admin
            given(userSecurityService.resolveApiKey(KEY))
                    .willReturn(Optional.of(new ResolvedApiKey(user, Set.of("*"))));

            // when
            Call result = call(requestWithKey("GET", "/api/admin/users"));

            // then
            assertThat(result.response().getStatus()).isEqualTo(HttpStatus.FORBIDDEN.value());
            assertThat(result.passedThrough()).isFalse();
            assertThat(currentAuthentication()).isNull();
        }

        @Test
        @DisplayName("không gửi header X-Api-Key → không resolve key, không set auth")
        void doesNothing_whenHeaderMissing() throws Exception {
            // when
            Call result = call(new MockHttpServletRequest("GET", "/api/orders"));

            // then
            verify(userSecurityService, never()).resolveApiKey(anyString());
            assertThat(currentAuthentication()).isNull();
            assertThat(result.passedThrough()).isTrue();
        }
    }
}
