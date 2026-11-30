package com.example.KendyDigital.testsupport.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;

import com.example.KendyDigital.model.user.UserRole;
import com.example.KendyDigital.security.AuthenticatedUser;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import java.io.IOException;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.oidc.IdTokenClaimNames;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * Dùng chung cho các slice test {@code @WebMvcTest} + {@code @Import(SecurityConfig.class)}.
 *
 * <p>Hai khám phá đã kiểm chứng bằng chạy thử Spring Security 7.0.5 / Spring Boot 4:</p>
 * <ol>
 *   <li>{@code SecurityConfig} khai báo chuỗi {@code oauth2Login} nên context slice
 *       <b>bắt buộc</b> phải có bean {@link ClientRegistrationRepository}, nếu không
 *       {@code SecurityFilterChain oauth2Security} không build được và context sập khi start.</li>
 *   <li>Filter được thay bằng mock thì mặc định KHÔNG làm gì → đứt filter chain
 *       (request dừng giữa chừng, MockMvc trả 200 rỗng). Phải bảo mỗi mock gọi tiếp
 *       {@code chain.doFilter(...)} thì request mới chảy tới DispatcherServlet.</li>
 * </ol>
 */
public final class WebMvcSliceSupport {

    private WebMvcSliceSupport() {
    }

    /**
     * Cung cấp ClientRegistrationRepository tối thiểu cho chuỗi {@code oauth2Login} của SecurityConfig.
     *
     * <p>⚠️ BẮT BUỘC dùng {@code @TestConfiguration} (không phải {@code @Configuration}):
     * {@code @TestConfiguration} mang {@code @TestComponent} nên bị LOẠI KHỎI component
     * scan — chỉ có tác dụng khi slice test {@code @Import} tường minh. Nếu đổi lại
     * {@code @Configuration} thường, {@code @SpringBootTest} quét package
     * {@code com.example.KendyDigital.**} sẽ nhặt class này vào MỌI full context và
     * bean {@code clientRegistrationRepository} xung đột với
     * {@code OAuth2ClientConfig} → {@code BeanDefinitionOverrideException} → toàn bộ
     * integration test chết (bug đã xảy ra thật trên Jenkins).</p>
     */
    @TestConfiguration(proxyBeanMethods = false)
    public static class OAuth2ClientTestConfig {

        @Bean
        ClientRegistrationRepository clientRegistrationRepository() {
            // Spring Security 7 đã xoá CommonOAuth2Provider → khai báo tay một client tối thiểu
            ClientRegistration google = ClientRegistration.withRegistrationId("google")
                    .clientId("test-client-id")
                    .clientSecret("test-client-secret")
                    .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                    .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                    .scope("openid", "email", "profile")
                    .authorizationUri("https://accounts.google.com/o/oauth2/v2/auth")
                    .tokenUri("https://www.googleapis.com/oauth2/v4/token")
                    .userInfoUri("https://openidconnect.googleapis.com/v1/userinfo")
                    .userNameAttributeName(IdTokenClaimNames.SUB)
                    .clientName("Google")
                    .build();
            return new InMemoryClientRegistrationRepository(google);
        }
    }

    /** Bảo các filter bị mock chỉ làm mỗi việc: chuyển tiếp request xuống chuỗi filter. */
    public static void passThroughFilters(Filter... filters) throws ServletException, IOException {
        for (Filter filter : filters) {
            doAnswer(invocation -> {
                FilterChain chain = invocation.getArgument(2, FilterChain.class);
                chain.doFilter(invocation.getArgument(0, ServletRequest.class),
                        invocation.getArgument(1, ServletResponse.class));
                return null;
            }).when(filter).doFilter(any(ServletRequest.class), any(ServletResponse.class), any(FilterChain.class));
        }
    }

    /**
     * Authentication mô phỏng đúng những gì {@code BearerTokenAuthenticationFilter} tạo ra:
     * principal là {@link AuthenticatedUser} (điều {@code CurrentUser.require()} yêu cầu).
     * Lưu ý {@code SecurityMockMvcRequestPostProcessors.jwt()} KHÔNG dùng được vì principal
     * của nó là {@code Jwt} → {@code CurrentUser.require()} ném 401 cho mọi request.
     */
    public static RequestPostProcessor authenticatedUser(Long userId, String email, UserRole role) {
        return authentication(new TestingAuthenticationToken(
                new AuthenticatedUser(userId, email, role), null, "ROLE_" + role.name()));
    }
}
