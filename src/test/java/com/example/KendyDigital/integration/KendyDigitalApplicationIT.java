package com.example.KendyDigital.integration;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Smoke test "nạp được full context" — nâng cấp từ KendyDigitalApplicationTests cũ.
 *
 * <p>Trước đây chạy trên H2 với Flyway tắt; nay chạy trên PostgreSQL 17 + Redis 7 thật
 * (Testcontainers) với Flyway V1–V11 và {@code ddl-auto=validate}: nếu migration lệch
 * với entity, test này fail ngay lập tức.</p>
 */
@DisplayName("Full application context boots on real PostgreSQL + Redis with Flyway migrations")
class KendyDigitalApplicationIT extends AbstractIntegrationIT {

    @Test
    void contextLoads_onRealPostgresAndRedis() {
        // given/when: context được khởi tạo bởi framework (AbstractIntegrationIT)
        // then: nếu đến được đây nghĩa là Flyway + Hibernate validate + mọi bean đều khoẻ
        assertThat(POSTGRES.isRunning()).isTrue();
        assertThat(REDIS.isRunning()).isTrue();
    }
}
