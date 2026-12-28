package com.example.KendyDigital.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.example.KendyDigital.config.AppSecurityProperties;
import com.example.KendyDigital.service.security.monitor.IpBanService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.ServletException;
import java.io.IOException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * Unit test filter chặn IP banned — KHÔNG khởi động Spring context.
 * <p>IP banned → 403 + JSON IP_BANNED; ban hết hạn (service trả false) → cho qua;
 * OPTIONS / actuator health / ws được miễn kiểm tra.</p>
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("IpBanFilter — chặn request từ IP bị cấm")
class IpBanFilterTest {

    private static final String BANNED_IP = "203.0.113.66";

    @Mock
    private IpBanService ipBanService;

    private IpBanFilter filter;

    @BeforeEach
    void setUp() {
        AppSecurityProperties securityProperties = new AppSecurityProperties();
        filter = new IpBanFilter(ipBanService, new ClientIpResolver(securityProperties), new ObjectMapper());
    }

    private MockHttpServletRequest request(String method, String path, String remoteAddr) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        request.setRemoteAddr(remoteAddr);
        return request;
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

    @Nested
    @DisplayName(" khi IP bị cấm ")
    class Banned {

        @Test
        @DisplayName("IP banned → 403 + JSON IP_BANNED, không đi tiếp vào chain")
        void returns403_whenIpBanned() throws Exception {
            // given
            MockHttpServletRequest request = request("POST", "/api/wallet", BANNED_IP);
            given(ipBanService.isBanned(BANNED_IP)).willReturn(true);

            // when
            Call result = call(request);

            // then
            assertThat(result.response().getStatus()).isEqualTo(403);
            assertThat(result.response().getContentType()).contains("application/json");
            assertThat(result.response().getContentAsString()).contains("IP_BANNED");
            assertThat(result.passedThrough()).isFalse();
        }

        @Test
        @DisplayName("IP được xác định qua X-Forwarded-For (proxy tin cậy) → chặn đúng IP thật")
        void checksRealClientIp_behindTrustedProxy() throws Exception {
            // given — request đến từ proxy tin cậy 127.0.0.1, IP thật nằm trong header
            MockHttpServletRequest request = request("GET", "/api/orders", "127.0.0.1");
            request.addHeader("X-Forwarded-For", BANNED_IP);
            given(ipBanService.isBanned(BANNED_IP)).willReturn(true);

            // when
            Call result = call(request);

            // then
            verify(ipBanService).isBanned(BANNED_IP);
            assertThat(result.response().getStatus()).isEqualTo(403);
        }
    }

    @Nested
    @DisplayName(" khi IP không bị cấm ")
    class NotBanned {

        @Test
        @DisplayName("IP chưa bị cấm → cho qua vào chain")
        void passesThrough_whenIpNotBanned() throws Exception {
            // given
            MockHttpServletRequest request = request("GET", "/api/wallet", BANNED_IP);
            given(ipBanService.isBanned(BANNED_IP)).willReturn(false);

            // when
            Call result = call(request);

            // then
            assertThat(result.response().getStatus()).isEqualTo(200);
            assertThat(result.passedThrough()).isTrue();
        }

        @Test
        @DisplayName("ban đã hết hạn → service không còn coi là banned → cho qua")
        void passesThrough_whenBanExpired() throws Exception {
            // given — ban hết hạn: isBanned trả false (query/counter chỉ tính ban còn hạn)
            MockHttpServletRequest request = request("GET", "/api/wallet", BANNED_IP);
            given(ipBanService.isBanned(BANNED_IP)).willReturn(false);

            // when
            Call result = call(request);

            // then
            assertThat(result.passedThrough()).isTrue();
            verify(ipBanService).isBanned(BANNED_IP);
        }
    }

    @Nested
    @DisplayName(" các request được miễn kiểm tra (shouldNotFilter) ")
    class ExemptRequests {

        @ParameterizedTest(name = "[{index}] {0} {1} → bỏ qua filter")
        @CsvSource({
                "OPTIONS, /api/wallet",
                "GET, /actuator/health",
                "GET, /actuator/health/liveness",
                "GET, /ws/chat"
        })
        @DisplayName("OPTIONS / actuator health / ws không bị kiểm tra IP ban")
        void skipsFilter_forExemptRequests(String method, String path) throws Exception {
            // given
            MockHttpServletRequest request = request(method, path, BANNED_IP);

            // when
            Call result = call(request);

            // then — không hề tra cứu ban, request đi thẳng vào chain
            verify(ipBanService, never()).isBanned(anyString());
            assertThat(result.passedThrough()).isTrue();
        }
    }
}
