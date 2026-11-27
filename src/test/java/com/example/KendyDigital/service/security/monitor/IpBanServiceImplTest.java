package com.example.KendyDigital.service.security.monitor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.example.KendyDigital.common.ClientIpResolver;
import com.example.KendyDigital.config.AppSecurityProperties;
import com.example.KendyDigital.config.SecurityMonitorProperties;
import com.example.KendyDigital.model.security.IpBan;
import com.example.KendyDigital.model.security.IpBanSource;
import com.example.KendyDigital.model.security.SecurityEvent;
import com.example.KendyDigital.model.security.SecurityEventType;
import com.example.KendyDigital.repository.IpBanRepository;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageRequest;

/**
 * Unit test bộ phận cấm IP của security monitor.
 * <p>Ban có expiry, auto-ban từ alert ({@code AUTO_RULE}) tôn trọng dry-run/allowlist,
 * IP trong allowlist không bao giờ bị cấm, CIDR được cache nội bộ.</p>
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("IpBanServiceImpl — cấm IP")
class IpBanServiceImplTest {

    private static final String IP = "203.0.113.10";

    @Mock
    private IpBanRepository ipBanRepository;
    @Mock
    private SecurityCounters counters;
    @Mock
    private SecurityEventWriter eventWriter;

    private SecurityMonitorProperties monitorProperties;
    private AppSecurityProperties appSecurityProperties;
    private IpBanServiceImpl ipBanService;

    @BeforeEach
    void setUp() {
        monitorProperties = new SecurityMonitorProperties();
        appSecurityProperties = new AppSecurityProperties();
        ipBanService = new IpBanServiceImpl(ipBanRepository, counters, monitorProperties,
                appSecurityProperties, new ClientIpResolver(appSecurityProperties), eventWriter);
    }

    private IpBan ban(String ipOrCidr, Duration ttl) {
        return new IpBan(ipOrCidr, "brute force", IpBanSource.MANUAL, null, null,
                ttl == null ? null : Instant.now().plus(ttl));
    }

    @Nested
    @DisplayName(" khi kiểm tra IP bị cấm (isBanned) ")
    class IsBanned {

        @Test
        @DisplayName("counter fast-path đang giữ cờ ban → true, không truy vấn DB")
        void returnsTrue_whenCounterFastPathHasBan() {
            // given
            given(counters.get("sec:ban:" + IP)).willReturn("1");

            // when
            boolean banned = ipBanService.isBanned(IP);

            // then
            assertThat(banned).isTrue();
            verify(ipBanRepository, never()).findActiveByIpOrCidr(anyString(), any());
        }

        @Test
        @DisplayName("DB có ban còn hạn → true, ghi hitCount, cache lại vào counter")
        void returnsTrue_whenRepositoryHasActiveBan() {
            // given
            IpBan ban = ban(IP, Duration.ofHours(2));
            given(counters.get("sec:ban:" + IP)).willReturn(null);
            given(ipBanRepository.findActiveByIpOrCidr(eq(IP), any(Instant.class))).willReturn(List.of(ban));

            // when
            boolean banned = ipBanService.isBanned(IP);

            // then
            assertThat(banned).isTrue();
            assertThat(ban.getHitCount()).isEqualTo(1);
            verify(ipBanRepository).saveAll(any());
            verify(counters).set(eq("sec:ban:" + IP), eq("1"), any(Duration.class));
        }

        @Test
        @DisplayName("không có ban nào → false")
        void returnsFalse_whenNoBanExists() {
            // given
            given(counters.get("sec:ban:" + IP)).willReturn(null);
            given(ipBanRepository.findActiveByIpOrCidr(eq(IP), any(Instant.class))).willReturn(List.of());

            // when
            boolean banned = ipBanService.isBanned(IP);

            // then
            assertThat(banned).isFalse();
            verify(ipBanRepository, never()).saveAll(any());
        }

        @Test
        @DisplayName("ban đã hết hạn (query chỉ trả ban còn active) → false")
        void returnsFalse_whenOnlyExpiredBanExists() {
            // given — ban hết hạn 1 giờ trước, repository (findActiveByIpOrCidr) không trả về nó
            IpBan expired = new IpBan(IP, "old", IpBanSource.MANUAL, null, null,
                    Instant.now().minus(1, ChronoUnit.HOURS));
            assertThat(expired.isActive()).isFalse();
            given(counters.get("sec:ban:" + IP)).willReturn(null);
            given(ipBanRepository.findActiveByIpOrCidr(eq(IP), any(Instant.class))).willReturn(List.of());

            // when
            boolean banned = ipBanService.isBanned(IP);

            // then — ban hết hạn không còn chặn request
            assertThat(banned).isFalse();
        }

        @Test
        @DisplayName("CIDR trong cache khớp IP → true; IP ngoài dải → false")
        void returnsTrue_whenCidrCacheMatches() {
            // given — cache CIDR được nạp từ DB
            given(ipBanRepository.findActive(any(Instant.class), any()))
                    .willReturn(List.of(ban("10.0.0.0/8", null)));
            ipBanService.refreshCidrCache();

            // when
            boolean insideRange = ipBanService.isBanned("10.1.2.3");
            boolean outsideRange = ipBanService.isBanned("192.168.1.1");

            // then
            assertThat(insideRange).isTrue();
            assertThat(outsideRange).isFalse();
        }

        @Test
        @DisplayName("DB lỗi (RuntimeException) → không ném exception, trả false")
        void returnsFalse_whenRepositoryUnavailable() {
            // given
            given(counters.get("sec:ban:" + IP)).willReturn(null);
            given(ipBanRepository.findActiveByIpOrCidr(anyString(), any(Instant.class)))
                    .willThrow(new RuntimeException("db down"));

            // when
            boolean banned = ipBanService.isBanned(IP);

            // then — fail-open cho việc kiểm tra, không làm sập request
            assertThat(banned).isFalse();
        }

        @ParameterizedTest(name = "[{index}] ip = \"{0}\" → false")
        @NullAndEmptySource
        @ValueSource(strings = {"   "})
        @DisplayName("IP null/rỗng → false")
        void returnsFalse_whenIpMissing(String ip) {
            assertThat(ipBanService.isBanned(ip)).isFalse();
        }
    }

    @Nested
    @DisplayName(" khi kiểm tra allowlist ")
    class Allowlist {

        @Test
        @DisplayName("IP trong autoBanAllowlist của monitor → allowlisted")
        void matchesMonitorAutoBanAllowlist() {
            // given
            monitorProperties.getAutoBanAllowlist().add("10.0.0.5");

            // when
            boolean allowlisted = ipBanService.isAllowlisted("10.0.0.5");

            // then
            assertThat(allowlisted).isTrue();
            assertThat(ipBanService.isAllowlisted("10.0.0.6")).isFalse();
        }

        @Test
        @DisplayName("IP nằm trong dải CIDR allowlist của app.security → allowlisted")
        void matchesAppSecurityCidrAllowlist() {
            // given
            appSecurityProperties.getIpAllowlist().add("192.168.0.0/16");

            // when
            boolean allowlisted = ipBanService.isAllowlisted("192.168.1.10");

            // then
            assertThat(allowlisted).isTrue();
            assertThat(ipBanService.isAllowlisted("10.0.0.5")).isFalse();
        }

        @ParameterizedTest(name = "[{index}] ip = \"{0}\" → false")
        @NullAndEmptySource
        @ValueSource(strings = {"   "})
        @DisplayName("IP null/rỗng → không allowlist")
        void returnsFalse_whenIpMissing(String ip) {
            assertThat(ipBanService.isAllowlisted(ip)).isFalse();
        }
    }

    @Nested
    @DisplayName(" khi ban thủ công (MANUAL) ")
    class ManualBan {

        @Test
        @DisplayName("ban có expiry → lưu đúng expiresAt, set counter, ghi sự kiện IP_BANNED")
        void savesBanWithExpiry_andWritesSecurityEvent() {
            // given
            given(ipBanRepository.save(any(IpBan.class))).willAnswer(invocation -> invocation.getArgument(0));

            // when
            IpBan saved = ipBanService.ban(IP, "brute force", IpBanSource.MANUAL, null, 7L,
                    Duration.ofHours(2));

            // then — bản ghi có expiry đúng 2 giờ
            assertThat(saved.getIpOrCidr()).isEqualTo(IP);
            assertThat(saved.getSource()).isEqualTo(IpBanSource.MANUAL);
            assertThat(saved.getCreatedBy()).isEqualTo(7L);
            assertThat(saved.getExpiresAt()).isCloseTo(Instant.now().plus(Duration.ofHours(2)),
                    within(5, ChronoUnit.SECONDS));

            // then — counter và security event
            verify(counters).set("sec:ban:" + IP, "1", Duration.ofHours(2));
            ArgumentCaptor<SecurityEvent> event = ArgumentCaptor.forClass(SecurityEvent.class);
            verify(eventWriter).write(event.capture());
            assertThat(event.getValue().getType()).isEqualTo(SecurityEventType.IP_BANNED);
            assertThat(event.getValue().getIp()).isEqualTo(IP);
        }

        @Test
        @DisplayName("ttl null → ban vĩnh viễn (expiresAt null), counter TTL 10 năm")
        void savesPermanentBan_whenTtlNull() {
            // given
            given(ipBanRepository.save(any(IpBan.class))).willAnswer(invocation -> invocation.getArgument(0));

            // when
            IpBan saved = ipBanService.ban(IP, "abuse", IpBanSource.MANUAL, null, 7L, null);

            // then
            assertThat(saved.getExpiresAt()).isNull();
            verify(counters).set("sec:ban:" + IP, "1", Duration.ofDays(3650));
        }

        @Test
        @DisplayName("ban CIDR → đưa vào cache nội bộ, chặn IP nằm trong dải")
        void bansCidr_thenBlocksContainedIp() {
            // given
            given(ipBanRepository.save(any(IpBan.class))).willAnswer(invocation -> invocation.getArgument(0));

            // when
            ipBanService.ban("10.0.0.0/8", "cloud provider", IpBanSource.MANUAL, null, 7L, Duration.ofHours(1));

            // then — IP trong dải bị cấm, ngoài dải thì không; CIDR không set counter theo IP
            assertThat(ipBanService.isBanned("10.1.2.3")).isTrue();
            assertThat(ipBanService.isBanned("11.0.0.1")).isFalse();
            verify(counters, never()).set(anyString(), anyString(), any(Duration.class));
        }

        @ParameterizedTest(name = "[{index}] ipOrCidr = \"{0}\" → không ban")
        @NullAndEmptySource
        @ValueSource(strings = {"   "})
        @DisplayName("ipOrCidr null/rỗng → trả null, không lưu gì")
        void returnsNull_whenIpOrCidrMissing(String ipOrCidr) {
            // when
            IpBan result = ipBanService.ban(ipOrCidr, "reason", IpBanSource.MANUAL, null, 7L, Duration.ofHours(1));

            // then
            assertThat(result).isNull();
            verify(ipBanRepository, never()).save(any(IpBan.class));
        }
    }

    @Nested
    @DisplayName(" khi TỰ ĐỘNG ban từ alert (AUTO_RULE) ")
    class AutoBan {

        @Test
        @DisplayName("dry-run bật (mặc định) → không ban thật, chỉ log")
        void doesNotBan_whenDryRunEnabled() {
            // given — SecurityMonitorProperties mặc định dryRun = true

            // when
            IpBan result = ipBanService.ban(IP, "risk score 150", IpBanSource.AUTO_RULE, "RISK-150", null,
                    Duration.ofHours(24));

            // then
            assertThat(result).isNull();
            verify(ipBanRepository, never()).save(any(IpBan.class));
            verify(eventWriter, never()).write(any(SecurityEvent.class));
        }

        @Test
        @DisplayName("blockEnabled = false → không ban")
        void doesNotBan_whenBlockingDisabled() {
            // given
            monitorProperties.setDryRun(false);
            monitorProperties.setBlockEnabled(false);

            // when
            IpBan result = ipBanService.ban(IP, "risk score 150", IpBanSource.AUTO_RULE, "RISK-150", null,
                    Duration.ofHours(24));

            // then
            assertThat(result).isNull();
            verify(ipBanRepository, never()).save(any(IpBan.class));
        }

        @Test
        @DisplayName("IP nằm trong allowlist → không tự ban (tránh khóa nhầm hệ thống)")
        void doesNotBan_whenIpAllowlisted() {
            // given
            monitorProperties.setDryRun(false);
            appSecurityProperties.getIpAllowlist().add(IP);

            // when
            IpBan result = ipBanService.ban(IP, "risk score 150", IpBanSource.AUTO_RULE, "RISK-150", null,
                    Duration.ofHours(24));

            // then
            assertThat(result).isNull();
            verify(ipBanRepository, never()).save(any(IpBan.class));
        }

        @ParameterizedTest(name = "[{index}] lần thứ {0} bị ban trong 24h → TTL {1} giờ")
        @CsvSource({
                "1, 2",
                "2, 6",
                "3, 24"
        })
        @DisplayName("escalation: tái phạm → TTL dài dần (base → 6h → maxBanHours)")
        void escalatesTtl_onRepeatedOffenses(long offenseCount, long expectedHours) {
            // given
            monitorProperties.setDryRun(false);
            given(counters.increment(eq("sec:banfreq:" + IP), any(Duration.class))).willReturn(offenseCount);
            given(ipBanRepository.save(any(IpBan.class))).willAnswer(invocation -> invocation.getArgument(0));

            // when — rule đề xuất 2 giờ
            IpBan saved = ipBanService.ban(IP, "risk score 90", IpBanSource.AUTO_RULE, "RISK-90", null,
                    Duration.ofHours(2));

            // then
            assertThat(saved.getExpiresAt()).isCloseTo(Instant.now().plus(Duration.ofHours(expectedHours)),
                    within(5, ChronoUnit.SECONDS));
        }

        @Test
        @DisplayName("TTL đề xuất vượt maxBanHours → bị cắt xuống mức tối đa")
        void capsTtl_atMaxBanHours() {
            // given
            monitorProperties.setDryRun(false);
            monitorProperties.setMaxBanHours(24);
            given(counters.increment(eq("sec:banfreq:" + IP), any(Duration.class))).willReturn(1L);
            given(ipBanRepository.save(any(IpBan.class))).willAnswer(invocation -> invocation.getArgument(0));

            // when — rule đề xuất 100 giờ
            IpBan saved = ipBanService.ban(IP, "risk score 150", IpBanSource.AUTO_RULE, "RISK-150", null,
                    Duration.ofHours(100));

            // then — chỉ ban tối đa 24 giờ
            assertThat(saved.getExpiresAt()).isCloseTo(Instant.now().plus(Duration.ofHours(24)),
                    within(5, ChronoUnit.SECONDS));
        }
    }

    @Nested
    @DisplayName(" khi gỡ ban (unban) ")
    class Unban {

        @Test
        @DisplayName("đánh dấu revoked, xóa counter, ghi sự kiện IP_UNBANNED")
        void revokesBan_andClearsCounter() {
            // given
            IpBan ban = ban(IP, null);
            given(ipBanRepository.findById(7L)).willReturn(Optional.of(ban));

            // when
            ipBanService.unban(7L, 99L);

            // then
            assertThat(ban.getRevokedAt()).isNotNull();
            assertThat(ban.getRevokedBy()).isEqualTo(99L);
            verify(counters).delete("sec:ban:" + IP);
            ArgumentCaptor<SecurityEvent> event = ArgumentCaptor.forClass(SecurityEvent.class);
            verify(eventWriter).write(event.capture());
            assertThat(event.getValue().getType()).isEqualTo(SecurityEventType.IP_UNBANNED);
        }

        @Test
        @DisplayName("ban không tồn tại → không làm gì")
        void doesNothing_whenBanNotFound() {
            // given
            given(ipBanRepository.findById(7L)).willReturn(Optional.empty());

            // when
            ipBanService.unban(7L, 99L);

            // then
            verify(counters, never()).delete(anyString());
            verify(eventWriter, never()).write(any(SecurityEvent.class));
        }
    }

    @Nested
    @DisplayName(" khi liệt kê ban còn hạn (active) ")
    class ActiveList {

        @ParameterizedTest(name = "[{index}] limit = {0} → page size {1}")
        @CsvSource({
                "0, 1",
                "1, 1",
                "150, 150",
                "1000, 200"
        })
        @DisplayName("limit được kẹp trong khoảng [1, 200]")
        void clampsLimit_between1And200(int requested, int expectedPageSize) {
            // given
            given(ipBanRepository.findActive(any(Instant.class), any())).willReturn(List.of());

            // when
            ipBanService.active(requested);

            // then
            verify(ipBanRepository).findActive(any(Instant.class), eq(PageRequest.of(0, expectedPageSize)));
        }
    }
}
