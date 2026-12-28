package com.example.KendyDigital.service.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import com.example.KendyDigital.common.ClientIpResolver;
import com.example.KendyDigital.config.AppSecurityProperties;
import com.example.KendyDigital.model.auth.AuthSession;
import com.example.KendyDigital.model.security.SecurityEventType;
import com.example.KendyDigital.model.security.SecuritySeverity;
import com.example.KendyDigital.model.user.UserAccount;
import com.example.KendyDigital.repository.AuthSessionRepository;
import com.example.KendyDigital.repository.UserAccountRepository;
import com.example.KendyDigital.service.auth.impl.AuthTokenServiceImpl;
import com.example.KendyDigital.service.security.monitor.GeoIpService;
import com.example.KendyDigital.service.security.monitor.SecuritySignal;
import com.example.KendyDigital.service.security.monitor.SecuritySignalService;
import com.example.KendyDigital.testsupport.builder.UserAccountBuilder;

import jakarta.servlet.http.Cookie;

/**
 * Unit test AuthTokenServiceImpl — phiên đăng nhập (session token).
 * <p>TTL 12 giờ, revoke session cũ nhất khi vượt max-active-sessions,
 * chỉ lưu sha256(token), deviceHash, và phát SecuritySignal khi bất thường.</p>
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("AuthTokenServiceImpl — phiên đăng nhập (session token)")
class AuthTokenServiceImplTest {

    private static final int MAX_ACTIVE_SESSIONS = 3;
    private static final Duration TTL = Duration.ofHours(12);
    private static final String CLIENT_IP = "203.0.113.7";
    private static final String USER_AGENT = "Mozilla/5.0 KendyUnitTest/1.0";

    @Mock
    private AuthSessionRepository authSessionRepository;
    @Mock
    private UserAccountRepository userAccountRepository;
    @Mock
    private ClientIpResolver clientIpResolver;
    @Mock
    private GeoIpService geoIpService;
    @Mock
    private SecuritySignalService securitySignalService;

    private AuthTokenServiceImpl authTokenService;

    @BeforeEach
    void setUp() {
        // max-active-sessions inject qua @Value nên dựng thủ công để kiểm soát giá trị
        authTokenService = new AuthTokenServiceImpl(authSessionRepository, userAccountRepository,
                MAX_ACTIVE_SESSIONS, new AppSecurityProperties(), clientIpResolver, geoIpService,
                securitySignalService);
    }

    @AfterEach
    void cleanUpRequestContext() {
        RequestContextHolder.resetRequestAttributes();
    }

    private static UserAccount activeUser() {
        return UserAccountBuilder.aUser().withId(9L).build();
    }

    private void givenCurrentRequest(String userAgent) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("User-Agent", userAgent);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    private void stubIssueContext() {
        given(clientIpResolver.resolveCurrent()).willReturn(CLIENT_IP);
        given(geoIpService.lookup(CLIENT_IP)).willReturn(new GeoIpService.GeoInfo("VN", "AS45899", true));
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private AuthSession capturedSavedSession() {
        ArgumentCaptor<AuthSession> captor = ArgumentCaptor.forClass(AuthSession.class);
        verify(authSessionRepository).save(captor.capture());
        return captor.getValue();
    }

    @Nested
    @DisplayName(" khi PHÁT HÀNH phiên (issue) ")
    class Issue {

        @Test
        @DisplayName("TTL phiên là 12 giờ và ghi đúng bối cảnh đăng nhập (IP, country, ASN, deviceHash)")
        void expiresAfterTwelveHours_andStoresLoginContext() {
            // given
            UserAccount user = activeUser();
            given(authSessionRepository.findAllByUser_IdAndRevokedAtIsNullOrderByCreatedAtAsc(9L))
                    .willReturn(List.of());
            stubIssueContext();
            givenCurrentRequest(USER_AGENT);
            Instant before = Instant.now();

            // when
            AuthTokenService.IssuedToken issued = authTokenService.issue(user, new MockHttpServletResponse());
            Instant after = Instant.now();

            // then — TTL 12h
            AuthSession session = capturedSavedSession();
            assertThat(session.getExpiresAt()).isCloseTo(before.plus(TTL), within(5, ChronoUnit.SECONDS));
            assertThat(issued.expiresAt()).isEqualTo(session.getExpiresAt());

            // then — bối cảnh phiên
            assertThat(session.getCreatedIp()).isEqualTo(CLIENT_IP);
            assertThat(session.getLastIp()).isEqualTo(CLIENT_IP);
            assertThat(session.getCountry()).isEqualTo("VN");
            assertThat(session.getAsn()).isEqualTo("AS45899");
            assertThat(session.getUser()).isSameAs(user);
            // deviceHash = sha256(userAgent), KHÔNG lưu userAgent dạng băm nhầm
            assertThat(session.getUserAgent()).isEqualTo(USER_AGENT);
            assertThat(session.getDeviceHash()).isEqualTo(sha256Hex(USER_AGENT));

            // then — ghi lại bối cảnh đăng nhập cho user
            assertThat(user.getLastLoginIp()).isEqualTo(CLIENT_IP);
            assertThat(user.getLastLoginCountry()).isEqualTo("VN");
            verify(userAccountRepository).save(user);

            // phiên bình thường không phát signal
            verify(securitySignalService, never()).record(any());
        }

        @Test
        @DisplayName("chỉ lưu sha256(token) — KHÔNG lưu token thô trong DB")
        void storesOnlySha256HashOfToken() {
            // given — không có request context → không có userAgent
            UserAccount user = activeUser();
            given(authSessionRepository.findAllByUser_IdAndRevokedAtIsNullOrderByCreatedAtAsc(9L))
                    .willReturn(List.of());
            given(clientIpResolver.resolveCurrent()).willReturn(CLIENT_IP);
            given(geoIpService.lookup(CLIENT_IP)).willReturn(GeoIpService.GeoInfo.unknown());

            // when
            AuthTokenService.IssuedToken issued = authTokenService.issue(user, new MockHttpServletResponse());

            // then — hash lưu đúng sha256(token), không trùng token thô
            AuthSession session = capturedSavedSession();
            assertThat(session.getTokenHash()).isEqualTo(sha256Hex(issued.token()));
            assertThat(session.getTokenHash()).isNotEqualTo(issued.token());
            assertThat(session.getTokenHash()).matches("[0-9a-f]{64}");
            assertThat(issued.token()).isNotEqualTo(session.getTokenHash());
            // không có request context → không có userAgent/deviceHash
            assertThat(session.getUserAgent()).isNull();
            assertThat(session.getDeviceHash()).isNull();
        }

        @Test
        @DisplayName("set cookie access_token: HttpOnly, path /, maxAge 12 giờ, SameSite Lax")
        void setsHttpOnlyCookie_withTwelveHoursMaxAge() {
            // given
            UserAccount user = activeUser();
            given(authSessionRepository.findAllByUser_IdAndRevokedAtIsNullOrderByCreatedAtAsc(9L))
                    .willReturn(List.of());
            stubIssueContext();
            MockHttpServletResponse response = new MockHttpServletResponse();

            // when
            AuthTokenService.IssuedToken issued = authTokenService.issue(user, response);

            // then
            Cookie cookie = response.getCookie("access_token");
            assertThat(cookie).isNotNull();
            assertThat(cookie.getValue()).isEqualTo(issued.token());
            assertThat(cookie.isHttpOnly()).isTrue();
            assertThat(cookie.getMaxAge()).isEqualTo((int) TTL.getSeconds());
            assertThat(cookie.getPath()).isEqualTo("/");
            assertThat(cookie.getAttribute("SameSite")).isEqualTo("Lax");
        }

        @ParameterizedTest(name = "[{index}] đang có {0} phiên hoạt động → revoke {1} phiên cũ nhất")
        @MethodSource("sessionOverflowCases")
        @DisplayName("vượt max-active-sessions (3) → revoke session cũ nhất trước")
        void revokesOldestSessions_whenExceedingMaxActiveSessions(int existingCount, int expectedRevoked) {
            // given — các phiên đã sắp theo createdAt tăng dần (cũ nhất đầu tiên)
            UserAccount user = activeUser();
            List<AuthSession> existing = new ArrayList<>();
            for (int i = 0; i < existingCount; i++) {
                existing.add(new AuthSession("hash-" + i, user, Instant.now().plus(TTL)));
            }
            given(authSessionRepository.findAllByUser_IdAndRevokedAtIsNullOrderByCreatedAtAsc(9L))
                    .willReturn(existing);
            stubIssueContext();

            // when
            authTokenService.issue(user, new MockHttpServletResponse());

            // then — đúng số phiên cũ nhất bị revoke, phiên mới giữ nguyên
            for (int i = 0; i < existingCount; i++) {
                if (i < expectedRevoked) {
                    assertThat(existing.get(i).getRevokedAt()).as("phiên cũ #%d bị revoke", i).isNotNull();
                } else {
                    assertThat(existing.get(i).getRevokedAt()).as("phiên #%d vẫn còn hiệu lực", i).isNull();
                }
            }
            // phiên mới vẫn được lưu bình thường
            assertThat(capturedSavedSession().getTokenHash()).matches("[0-9a-f]{64}");
        }

        static Stream<Arguments> sessionOverflowCases() {
            return Stream.of(
                    Arguments.of(2, 0), // dưới giới hạn → không revoke ai
                    Arguments.of(3, 1), // vừa chạm giới hạn → revoke đúng 1 phiên cũ nhất
                    Arguments.of(5, 3)); // vượt 2 → revoke 3 phiên cũ nhất
        }
    }

    @Nested
    @DisplayName(" khi XÁC MINH token (resolveUser) ")
    class ResolveUser {

        @Test
        @DisplayName("token hợp lệ → tra cứu bằng sha256(token), trả về user và markUsed")
        void resolvesUser_whenTokenValid() {
            // given
            UserAccount user = activeUser();
            AuthSession session = new AuthSession(sha256Hex("raw-token"), user, Instant.now().plus(TTL));
            session.setCreatedIp(CLIENT_IP);
            given(authSessionRepository.findByTokenHash(sha256Hex("raw-token"))).willReturn(Optional.of(session));
            given(clientIpResolver.resolveCurrent()).willReturn(CLIENT_IP);

            // when
            Optional<UserAccount> resolved = authTokenService.resolveUser("raw-token");

            // then — repository được hỏi bằng hash, không phải token thô
            verify(authSessionRepository).findByTokenHash(sha256Hex("raw-token"));
            assertThat(resolved).contains(user);
            assertThat(session.getLastUsedAt()).isNotNull();
            assertThat(session.getLastIp()).isEqualTo(CLIENT_IP);
            verify(securitySignalService, never()).record(any());
        }

        @Test
        @DisplayName("token null hoặc blank → trả Optional.empty, không chạm repository")
        void returnsEmpty_whenTokenNullOrBlank() {
            // when/then
            assertThat(authTokenService.resolveUser(null)).isEmpty();
            assertThat(authTokenService.resolveUser("")).isEmpty();
            assertThat(authTokenService.resolveUser("   ")).isEmpty();

            verifyNoInteractions(authSessionRepository, clientIpResolver, securitySignalService);
        }

        @Test
        @DisplayName("token không tồn tại → Optional.empty, không phát signal")
        void returnsEmpty_whenTokenUnknown() {
            // given
            given(authSessionRepository.findByTokenHash(sha256Hex("nope"))).willReturn(Optional.empty());

            // when/then
            assertThat(authTokenService.resolveUser("nope")).isEmpty();
            verify(securitySignalService, never()).record(any());
        }

        @Test
        @DisplayName("session đã revoke → Optional.empty và phát signal REVOKED_TOKEN_USED (HIGH)")
        void emitsRevokedTokenUsedSignal_whenRevokedSessionReused() {
            // given
            UserAccount user = activeUser();
            AuthSession session = new AuthSession(sha256Hex("raw-token"), user, Instant.now().plus(TTL));
            session.revoke();
            given(authSessionRepository.findByTokenHash(sha256Hex("raw-token"))).willReturn(Optional.of(session));
            given(clientIpResolver.resolveCurrent()).willReturn(CLIENT_IP);

            // when
            Optional<UserAccount> resolved = authTokenService.resolveUser("raw-token");

            // then
            assertThat(resolved).isEmpty();
            ArgumentCaptor<SecuritySignal> captor = ArgumentCaptor.forClass(SecuritySignal.class);
            verify(securitySignalService).record(captor.capture());
            SecuritySignal signal = captor.getValue();
            assertThat(signal.type()).isEqualTo(SecurityEventType.REVOKED_TOKEN_USED);
            assertThat(signal.severity()).isEqualTo(SecuritySeverity.HIGH);
            assertThat(signal.ip()).isEqualTo(CLIENT_IP);
            assertThat(signal.userId()).isEqualTo(9L);
            assertThat(signal.metadata()).contains("reason=revokedTokenReuse");
        }

        @Test
        @DisplayName("session hết hạn → Optional.empty, không phát signal")
        void returnsEmpty_whenSessionExpired() {
            // given
            UserAccount user = activeUser();
            AuthSession session = new AuthSession(sha256Hex("raw-token"), user, Instant.now().minusSeconds(60));
            given(authSessionRepository.findByTokenHash(sha256Hex("raw-token"))).willReturn(Optional.of(session));
            given(clientIpResolver.resolveCurrent()).willReturn(CLIENT_IP);

            // when
            Optional<UserAccount> resolved = authTokenService.resolveUser("raw-token");

            // then
            assertThat(resolved).isEmpty();
            assertThat(session.getRevokedAt()).isNotNull();
            verify(securitySignalService, never()).record(any());
        }

        @Test
        @DisplayName("đổi cả IP và thiết bị → phát signal SESSION_HIJACK_SUSPECTED (HIGH) nhưng session vẫn dùng được")
        void emitsSessionHijackSignal_whenIpAndDeviceBothChanged() {
            // given — request mới với IP và userAgent khác
            UserAccount user = activeUser();
            AuthSession session = new AuthSession(sha256Hex("raw-token"), user, Instant.now().plus(TTL));
            session.setLastIp("198.51.100.1");
            session.setDeviceHash(sha256Hex("OldDevice/1.0"));
            given(authSessionRepository.findByTokenHash(sha256Hex("raw-token"))).willReturn(Optional.of(session));
            given(clientIpResolver.resolveCurrent()).willReturn(CLIENT_IP);
            givenCurrentRequest("NewDevice/9.9");

            // when
            Optional<UserAccount> resolved = authTokenService.resolveUser("raw-token");

            // then — vẫn hợp lệ, chỉ phát cảnh báo
            assertThat(resolved).contains(user);
            ArgumentCaptor<SecuritySignal> captor = ArgumentCaptor.forClass(SecuritySignal.class);
            verify(securitySignalService).record(captor.capture());
            SecuritySignal signal = captor.getValue();
            assertThat(signal.type()).isEqualTo(SecurityEventType.SESSION_HIJACK_SUSPECTED);
            assertThat(signal.severity()).isEqualTo(SecuritySeverity.HIGH);
            assertThat(signal.userId()).isEqualTo(9L);
            assertThat(signal.metadata()).contains("previousIp=198.51.100.1", "reason=ipAndDeviceChanged");
        }

        @Test
        @DisplayName("chỉ đổi IP (cùng thiết bị) → KHÔNG phát signal session hijack")
        void emitsNoSignal_whenOnlyIpChanged() {
            // given
            UserAccount user = activeUser();
            AuthSession session = new AuthSession(sha256Hex("raw-token"), user, Instant.now().plus(TTL));
            session.setLastIp("198.51.100.1");
            session.setDeviceHash(sha256Hex("NewDevice/9.9"));
            given(authSessionRepository.findByTokenHash(sha256Hex("raw-token"))).willReturn(Optional.of(session));
            given(clientIpResolver.resolveCurrent()).willReturn(CLIENT_IP);
            givenCurrentRequest("NewDevice/9.9");

            // when
            Optional<UserAccount> resolved = authTokenService.resolveUser("raw-token");

            // then
            assertThat(resolved).contains(user);
            verify(securitySignalService, never()).record(any());
        }
    }

    @Nested
    @DisplayName(" khi THU HỒI phiên (revoke) ")
    class Revoke {

        @Test
        @DisplayName("revoke token đang hoạt động → session bị revoke và cookie bị xoá")
        void revokesSession_andClearsCookie() {
            // given
            UserAccount user = activeUser();
            AuthSession session = new AuthSession(sha256Hex("raw-token"), user, Instant.now().plus(TTL));
            given(authSessionRepository.findByTokenHashAndRevokedAtIsNull(sha256Hex("raw-token")))
                    .willReturn(Optional.of(session));
            MockHttpServletResponse response = new MockHttpServletResponse();

            // when
            authTokenService.revoke("raw-token", response);

            // then
            assertThat(session.getRevokedAt()).isNotNull();
            Cookie cookie = response.getCookie("access_token");
            assertThat(cookie).isNotNull();
            assertThat(cookie.getMaxAge()).isZero();
            assertThat(cookie.getValue()).isEmpty();
        }

        @Test
        @DisplayName("token không tồn tại → không lỗi, vẫn xoá cookie phía client")
        void clearsCookie_evenWhenTokenUnknown() {
            // given
            given(authSessionRepository.findByTokenHashAndRevokedAtIsNull(sha256Hex("nope")))
                    .willReturn(Optional.empty());
            MockHttpServletResponse response = new MockHttpServletResponse();

            // when
            authTokenService.revoke("nope", response);

            // then
            Cookie cookie = response.getCookie("access_token");
            assertThat(cookie).isNotNull();
            assertThat(cookie.getMaxAge()).isZero();
            verify(authSessionRepository, never()).save(any());
        }
    }
}
