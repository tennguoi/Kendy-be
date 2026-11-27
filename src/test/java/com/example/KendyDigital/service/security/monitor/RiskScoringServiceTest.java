package com.example.KendyDigital.service.security.monitor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import com.example.KendyDigital.config.SecurityMonitorProperties;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Unit test điểm rủi ro theo IP/user.
 * <p>Điểm cộng dồn theo từng signal (thời gian trôi <= 1h nên không decay),
 * có trần 1000, decay theo {@code riskDecayPercentPerHour} (mặc định giảm 50%/giờ),
 * key tách biệt giữa IP và user.</p>
 *
 * <p>Dùng {@link SecurityCounters} thật ở chế độ in-memory (Redis provider trả null)
 * để trạng thái cộng dồn là hành vi thật của pipeline.</p>
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("RiskScoringService — điểm rủi ro theo IP/user")
class RiskScoringServiceTest {

    private static final String IP = "203.0.113.10";

    @Mock
    private ObjectProvider<StringRedisTemplate> redisProvider;

    private SecurityMonitorProperties properties;
    private SecurityCounters counters;
    private RiskScoringService riskScoringService;

    @BeforeEach
    void setUp() {
        // Redis không có → SecurityCounters rơi về in-memory fallback (hành vi thật).
        // lenient() vì một số test chỉ đi qua nhánh guard (ip/user null) nên không chạm counter.
        lenient().when(redisProvider.getIfAvailable()).thenReturn(null);
        properties = new SecurityMonitorProperties();
        counters = new SecurityCounters(redisProvider);
        riskScoringService = new RiskScoringService(counters, properties);
    }

    @Nested
    @DisplayName(" khi cộng điểm theo loại signal ")
    class Accumulation {

        @Test
        @DisplayName("cộng dồn điểm qua nhiều signal cùng IP")
        void accumulatesPoints_acrossSignals() {
            // when — hai signal: 20 điểm rồi 30 điểm
            double afterFirst = riskScoringService.addIpRisk(IP, 20);
            double afterSecond = riskScoringService.addIpRisk(IP, 30);

            // then
            assertThat(afterFirst).isEqualTo(20.0);
            assertThat(afterSecond).isEqualTo(50.0);
            assertThat(riskScoringService.ipRisk(IP)).isEqualTo(50.0);
        }

        @Test
        @DisplayName("điểm tách biệt giữa IP khác nhau và giữa IP với user")
        void keepsSeparateScores_perIpAndUser() {
            // when
            riskScoringService.addIpRisk(IP, 20);
            riskScoringService.addIpRisk("198.51.100.5", 5);
            riskScoringService.addUserRisk(42L, 10);

            // then
            assertThat(riskScoringService.ipRisk(IP)).isEqualTo(20.0);
            assertThat(riskScoringService.ipRisk("198.51.100.5")).isEqualTo(5.0);
            assertThat(riskScoringService.userRisk(42L)).isEqualTo(10.0);
        }

        @Test
        @DisplayName("điểm bị chặn tại trần 1000")
        void capsScore_at1000() {
            // when
            double first = riskScoringService.addIpRisk(IP, 999);
            double second = riskScoringService.addIpRisk(IP, 999);

            // then
            assertThat(first).isEqualTo(999.0);
            assertThat(second).isEqualTo(1000.0);
        }

        @Test
        @DisplayName("points = 0 → không cộng điểm, trả về điểm hiện tại")
        void keepsScore_whenZeroPointsAdded() {
            // given
            riskScoringService.addIpRisk(IP, 20);

            // when
            double result = riskScoringService.addIpRisk(IP, 0);

            // then — điểm không đổi
            assertThat(result).isEqualTo(20.0);
            assertThat(riskScoringService.ipRisk(IP)).isEqualTo(20.0);
        }

        @ParameterizedTest(name = "[{index}] ip = \"{0}\" → 0")
        @NullAndEmptySource
        @ValueSource(strings = {"   "})
        @DisplayName("IP null/rỗng → 0 điểm, không lưu gì")
        void returnsZero_whenIpMissing(String ip) {
            assertThat(riskScoringService.addIpRisk(ip, 10)).isZero();
            assertThat(riskScoringService.ipRisk(ip)).isZero();
        }

        @Test
        @DisplayName("userId null → 0 điểm")
        void returnsZero_whenUserIdNull() {
            assertThat(riskScoringService.addUserRisk(null, 10)).isZero();
            assertThat(riskScoringService.userRisk(null)).isZero();
        }
    }

    @Nested
    @DisplayName(" khi điểm giảm dần theo thời gian (decay) ")
    class Decay {

        @Test
        @DisplayName("mặc định giảm 50%/giờ: 100 điểm sau 2 giờ còn 25, quá 24 giờ về 0")
        void decaysScore_byHalfEachHour_byDefault() {
            Instant t0 = Instant.parse("2026-01-01T00:00:00Z");
            Instant t2 = t0.plus(2, ChronoUnit.HOURS);
            try (MockedStatic<Instant> time = mockStatic(Instant.class, CALLS_REAL_METHODS)) {
                // given — cộng 100 điểm tại thời điểm t0
                time.when(Instant::now).thenReturn(t0);
                riskScoringService.addIpRisk(IP, 100);
                assertThat(riskScoringService.ipRisk(IP)).isEqualTo(100.0);

                // when — sau 2 giờ (retention 0.5^2)
                time.when(Instant::now).thenReturn(t2);

                // then
                assertThat(riskScoringService.ipRisk(IP)).isEqualTo(25.0);
            }
        }

        @Test
        @DisplayName("điểm dưới 1 sau khi decay → coi như 0")
        void floorsNegligibleScore_atZero() {
            Instant t0 = Instant.parse("2026-01-01T00:00:00Z");
            Instant t24 = t0.plus(24, ChronoUnit.HOURS);
            try (MockedStatic<Instant> time = mockStatic(Instant.class, CALLS_REAL_METHODS)) {
                // given
                time.when(Instant::now).thenReturn(t0);
                riskScoringService.addIpRisk(IP, 100);

                // when — sau 24 giờ: 100 * 0.5^24 < 1
                time.when(Instant::now).thenReturn(t24);

                // then
                assertThat(riskScoringService.ipRisk(IP)).isZero();
            }
        }

        @Test
        @DisplayName("riskDecayPercentPerHour = 100 → điểm không giảm")
        void keepsScore_whenDecayDisabled() {
            Instant t0 = Instant.parse("2026-01-01T00:00:00Z");
            Instant t3 = t0.plus(3, ChronoUnit.HOURS);
            try (MockedStatic<Instant> time = mockStatic(Instant.class, CALLS_REAL_METHODS)) {
                // given — cấu hình giữ 100% điểm mỗi giờ
                properties.setRiskDecayPercentPerHour(100);
                time.when(Instant::now).thenReturn(t0);
                riskScoringService.addIpRisk(IP, 100);

                // when — 3 giờ sau
                time.when(Instant::now).thenReturn(t3);

                // then
                assertThat(riskScoringService.ipRisk(IP)).isEqualTo(100.0);
            }
        }

        @Test
        @DisplayName("giá trị counter hỏng (không parse được) → 0, không ném exception")
        void returnsZero_whenStoredValueCorrupted() {
            Instant t0 = Instant.parse("2026-01-01T00:00:00Z");
            try (MockedStatic<Instant> time = mockStatic(Instant.class, CALLS_REAL_METHODS)) {
                // given — ghi giá trị rác vào chính counter mà service đang dùng (mô phỏng dữ liệu hỏng)
                time.when(Instant::now).thenReturn(t0);
                counters.set("sec:risk:ip:" + IP, "not-a-number|oops", java.time.Duration.ofHours(24));

                // when/then
                assertThat(riskScoringService.ipRisk(IP)).isZero();
            }
        }
    }

    @Nested
    @DisplayName(" khi reset điểm ")
    class Reset {

        @Test
        @DisplayName("resetIp xóa điểm của đúng IP đó")
        void resetIp_clearsOnlyThatIp() {
            // given
            riskScoringService.addIpRisk(IP, 50);
            riskScoringService.addIpRisk("198.51.100.5", 50);

            // when
            riskScoringService.resetIp(IP);

            // then
            assertThat(riskScoringService.ipRisk(IP)).isZero();
            assertThat(riskScoringService.ipRisk("198.51.100.5")).isEqualTo(50.0);
        }

        @Test
        @DisplayName("resetUser xóa điểm của user")
        void resetUser_clearsScore() {
            // given
            riskScoringService.addUserRisk(42L, 50);

            // when
            riskScoringService.resetUser(42L);

            // then
            assertThat(riskScoringService.userRisk(42L)).isZero();
        }

        @Test
        @DisplayName("reset với null không ném exception")
        void toleratesNull_whenResetting() {
            assertThatCode(() -> {
                riskScoringService.resetIp(null);
                riskScoringService.resetUser(null);
            }).doesNotThrowAnyException();
        }
    }
}
