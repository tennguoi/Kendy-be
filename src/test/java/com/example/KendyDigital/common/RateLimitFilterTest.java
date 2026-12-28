package com.example.KendyDigital.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.example.KendyDigital.config.AppSecurityProperties;
import com.example.KendyDigital.config.RateLimitProperties;
import com.example.KendyDigital.model.security.SecurityEventType;
import com.example.KendyDigital.model.user.UserRole;
import com.example.KendyDigital.repository.SystemSettingRepository;
import com.example.KendyDigital.security.AuthenticatedUser;
import com.example.KendyDigital.service.audit.AuditService;
import com.example.KendyDigital.service.security.monitor.SecuritySignal;
import com.example.KendyDigital.service.security.monitor.SecuritySignalService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.ServletException;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.MessageSource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * Unit test rate limit filter — KHÔNG khởi động Spring context.
 * <p>429 sau N request trong window 60s; key theo IP (riêng cho /api/deposits là theo user);
 * Redis không có → fallback in-memory; tắt cấu hình → pass-through.
 * Chưa vượt window 60s được mô phỏng bằng đồng hồ tĩnh (không sleep).</p>
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("RateLimitFilter — giới hạn request theo IP")
class RateLimitFilterTest {

    private static final String IP = "203.0.113.7";
    private static final String LOGIN_PATH = "/api/auth/login";

    @Mock
    private SystemSettingRepository systemSettingRepository;
    @Mock
    private ObjectProvider<StringRedisTemplate> redisTemplateProvider;
    @Mock
    private MessageSource messageSource;
    @Mock
    private SecuritySignalService securitySignalService;
    @Mock
    private AuditService auditService;

    private RateLimitProperties properties;
    private RateLimitFilter filter;

    @BeforeEach
    void setUp() {
        properties = new RateLimitProperties(); // enabled = true mặc định
        AppSecurityProperties securityProperties = new AppSecurityProperties();
        // Không có setting trong DB → dùng fallback từ properties
        given(systemSettingRepository.findById(anyString())).willReturn(Optional.empty());
        // Redis không có → bộ đếm in-memory.
        // lenient() vì pass-through (đã tắt / path không giới hạn) không chạm tới Redis.
        lenient().when(redisTemplateProvider.getIfAvailable()).thenReturn(null);
        filter = new RateLimitFilter(properties, securityProperties, systemSettingRepository,
                redisTemplateProvider, messageSource, new ObjectMapper(),
                new ClientIpResolver(securityProperties), securitySignalService, auditService);
    }

    @BeforeEach
    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    private MockHttpServletRequest request(String method, String path, String remoteAddr) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        request.setRemoteAddr(remoteAddr);
        return request;
    }

    private Call call(String method, String path) throws ServletException, IOException {
        return call(request(method, path, IP));
    }

    private Call call(MockHttpServletRequest request) throws ServletException, IOException {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        return new Call(response, chain);
    }

    private record Call(MockHttpServletResponse response, MockFilterChain chain) {
        boolean passedThrough() {
            return chain.getRequest() != null;
        }
    }

    private void stubTooManyRequestsMessage() {
        given(messageSource.getMessage(eq("error.tooManyRequests"), any(), any(Locale.class)))
                .willReturn("Too many requests");
    }

    @Nested
    @DisplayName(" khi vượt ngưỡng (429) ")
    class Rejection {

        @Test
        @DisplayName("request thứ (N+1) trong window → 429 + Retry-After 60, không đi tiếp vào chain")
        void returns429_afterLimitRequestsInWindow() throws Exception {
            // given — giới hạn 3 request/phút cho POST /api/auth/login
            properties.setAuthPerMinute(3);
            stubTooManyRequestsMessage();

            // when — 3 request đầu được cho qua
            for (int i = 0; i < 3; i++) {
                Call allowed = call("POST", LOGIN_PATH);
                assertThat(allowed.response().getStatus()).isEqualTo(200);
                assertThat(allowed.passedThrough()).isTrue();
            }

            // then — request thứ 4 bị từ chối
            Call rejected = call("POST", LOGIN_PATH);
            assertThat(rejected.response().getStatus()).isEqualTo(429);
            assertThat(rejected.response().getHeader("Retry-After")).isEqualTo("60");
            assertThat(rejected.response().getContentAsString()).contains("TOO_MANY_REQUESTS");
            assertThat(rejected.passedThrough()).isFalse();
        }

        @ParameterizedTest(name = "[{index}] {0} {1} → 429 sau {2} request")
        @CsvSource({
                "POST, /api/auth/login, 2",
                "POST, /api/deposits, 1",
                "POST, /api/orders, 1",
                "POST, /api/webhooks/sepay, 1",
                "GET, /api/tickets, 2"
        })
        @DisplayName("mỗi endpoint dùng đúng limit cấu hình riêng của nó")
        void returns429_afterConfiguredLimitPerEndpoint(String method, String path, int limit) throws Exception {
            // given — đặt cùng limit cho mọi nhóm endpoint để kiểm tra đúng số request
            properties.setAuthPerMinute(limit);
            properties.setDepositPerMinute(limit);
            properties.setFinancePerMinute(limit);
            properties.setWebhookPerMinute(limit);
            stubTooManyRequestsMessage();

            // when — đủ N request đầu
            for (int i = 0; i < limit; i++) {
                Call allowed = call(method, path);
                assertThat(allowed.passedThrough()).isTrue();
            }

            // then — request kế tiếp bị 429
            Call rejected = call(method, path);
            assertThat(rejected.response().getStatus()).isEqualTo(429);
            assertThat(rejected.passedThrough()).isFalse();
        }

        @Test
        @DisplayName("bị từ chối → ghi security signal RATE_LIMITED (risk 20) + audit hệ thống")
        void recordsSecuritySignal_andAudit_whenRejected() throws Exception {
            // given
            properties.setAuthPerMinute(1);
            stubTooManyRequestsMessage();
            call("POST", LOGIN_PATH); // request đầu: cho qua

            // when
            call("POST", LOGIN_PATH); // request thứ hai: 429

            // then
            ArgumentCaptor<SecuritySignal> signal = ArgumentCaptor.forClass(SecuritySignal.class);
            verify(securitySignalService).record(signal.capture());
            assertThat(signal.getValue().type()).isEqualTo(SecurityEventType.RATE_LIMITED);
            assertThat(signal.getValue().ip()).isEqualTo(IP);
            assertThat(signal.getValue().riskPoints()).isEqualTo(20);
            verify(auditService).recordSystem(eq("RATE_LIMIT_EXCEEDED"), eq("IP"), isNull(),
                    contains("ip=" + IP));
        }

        @Test
        @DisplayName("IP khác có ngân sách riêng — không bị đếm chung")
        void countsRequestsSeparately_perIp() throws Exception {
            // given
            properties.setAuthPerMinute(1);
            stubTooManyRequestsMessage();

            // when/then — IP A cạn ngân sách
            assertThat(call("POST", LOGIN_PATH).passedThrough()).isTrue();
            assertThat(call("POST", LOGIN_PATH).response().getStatus()).isEqualTo(429);

            // IP B vẫn được đi qua bình thường
            Call otherIp = call(request("POST", LOGIN_PATH, "198.51.100.99"));
            assertThat(otherIp.response().getStatus()).isEqualTo(200);
            assertThat(otherIp.passedThrough()).isTrue();
        }

        @Test
        @DisplayName("POST /api/deposits đếm theo user (đăng nhập) chứ không theo IP")
        void countsByUser_forDepositEndpoint() throws Exception {
            // given — user 42 đã đăng nhập
            properties.setDepositPerMinute(1);
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                    new AuthenticatedUser(42L, "user-42@test.local", UserRole.USER), null, List.of()));
            stubTooManyRequestsMessage();

            // when — hai request từ HAI IP khác nhau nhưng cùng user
            Call first = call(request("POST", "/api/deposits", "10.0.0.1"));
            Call second = call(request("POST", "/api/deposits", "10.0.0.2"));

            // then — ngân sách chung theo user nên request thứ hai bị 429
            assertThat(first.passedThrough()).isTrue();
            assertThat(second.response().getStatus()).isEqualTo(429);
        }
    }

    @Nested
    @DisplayName(" khi tắt rate limit hoặc path không giới hạn ")
    class PassThrough {

        @Test
        @DisplayName("app.rate-limit.enabled=false → mọi request đi qua, không đếm, không signal")
        void passesThrough_whenDisabled() throws Exception {
            // given
            properties.setEnabled(false);

            // when — nhiều request liên tiếp trên endpoint có giới hạn
            for (int i = 0; i < 10; i++) {
                Call result = call("POST", LOGIN_PATH);
                assertThat(result.response().getStatus()).isEqualTo(200);
                assertThat(result.passedThrough()).isTrue();
            }

            // then — không ghi signal/audit, không truy vấn Redis
            verifyNoInteractions(securitySignalService);
            verify(auditService, never()).recordSystem(anyString(), anyString(), any(), anyString());
        }

        @Test
        @DisplayName("path không thuộc nhóm giới hạn (limit = 0) → pass-through")
        void passesThrough_whenPathHasNoLimit() throws Exception {
            // when
            Call result = call("GET", "/api/products");

            // then
            assertThat(result.passedThrough()).isTrue();
            assertThat(result.response().getStatus()).isEqualTo(200);
            verifyNoInteractions(securitySignalService);
        }
    }

    @Nested
    @DisplayName(" theo window 60 giây ")
    class WindowReset {

        @Test
        @DisplayName("hết window 60s → bộ đếm reset, request được cho qua trở lại (không sleep)")
        void resetsCounter_afterWindowExpires() throws Exception {
            // given — giới hạn 2 request/phút, đồng hồ tĩnh tại t0
            properties.setAuthPerMinute(2);
            stubTooManyRequestsMessage();
            Instant t0 = Instant.parse("2026-01-01T00:00:00Z");
            Instant afterWindow = t0.plusSeconds(61);
            try (MockedStatic<Instant> time = mockStatic(Instant.class, CALLS_REAL_METHODS)) {
                time.when(Instant::now).thenReturn(t0);

                // 2 request đầu trong window được cho qua, thứ 3 bị 429
                assertThat(call("POST", LOGIN_PATH).passedThrough()).isTrue();
                assertThat(call("POST", LOGIN_PATH).passedThrough()).isTrue();
                assertThat(call("POST", LOGIN_PATH).response().getStatus()).isEqualTo(429);

                // when — thời gian trôi qua 61 giây (vượt window 60s)
                time.when(Instant::now).thenReturn(afterWindow);

                // then — window mới bắt đầu, request lại được cho qua
                Call afterReset = call("POST", LOGIN_PATH);
                assertThat(afterReset.response().getStatus()).isEqualTo(200);
                assertThat(afterReset.passedThrough()).isTrue();
            }
        }
    }
}
