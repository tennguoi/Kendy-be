package com.example.KendyDigital.integration;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.example.KendyDigital.testsupport.annotation.IntegrationTest;

/**
 * Class cha cho MỌI test tích hoá (`*IT`).
 *
 * <p>Khởi động 1 PostgreSQL 17 + 1 Redis 7 thật (Testcontainers) và chạy full
 * Spring context với profile {@code integration}:</p>
 * <ul>
 *   <li>Flyway bật → migration V1–V11 chạy thật trên PostgreSQL (trái tim của tầng này).</li>
 *   <li>{@code ddl-auto=validate} → Hibernate chỉ kiểm tra schema, không tự tạo.</li>
 *   <li>Tag {@code integration} (kế thừa từ {@link IntegrationTest}) để Failsafe chọn đúng tầng.</li>
 * </ul>
 *
 * <p><b>⚠️ Singleton container pattern — KHÔNG dùng {@code @Testcontainers/@Container}.</b>
 * Extension của Testcontainers stop container tĩnh sau MỖI class test; khi Spring context
 * được cache và tái dùng giữa các class, datasource vẫn trỏ container đã chết của class đầu
 * → Hikari "connection refused" và timeout hàng loạt ở các class sau (JobQueueServiceIT,
 * SePayWebhookIT...). Vì vậy container được start MỘT LẦN trong static block và sống suốt
 * JVM; connection được cấp qua {@code @DynamicPropertySource} (chạy lúc tạo context, trước
 * khi bean nào cần DB). Ryuk tự dọn container khi JVM kết thúc.</p>
 *
 * <p><b>Redis:</b> app đọc cấu hình qua {@code app.redis.*} (RedisAutoConfig), KHÔNG đọc
 * {@code spring.data.redis.*} — nên cũ dùng {@code @ServiceConnection(name = "redis")} thực
 * tế không có tác dụng (Redis trong IT luôn trỏ localhost:6379). Ở đây nối thẳng
 * {@code app.redis.host/port} vào container. Mọi Redis op trong app đều có fallback
 * in-memory khi Redis chết (SecurityCounters...) nên wiring này an toàn.</p>
 *
 * <p>Chạy bằng: {@code mvn verify -Pintegration} (cần Docker — Jenkins/local có Docker).</p>
 */
@IntegrationTest
public abstract class AbstractIntegrationIT {

    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");

    static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
                    .withExposedPorts(6379);

    static {
        // EncryptedCredentialAttributeConverter là JPA @Converter (Hibernate tự new, không
        // phải Spring bean) — chỉ đọc system property credential.encryption.key hoặc env
        // CREDENTIAL_ENCRYPTION_KEY, không đọc được Spring property. Profile "integration"
        // không rơi vào dev-fallback của converter (chỉ cho dev/local/test), nên khi chạy IT
        // trực tiếp từ IDE (không qua -Pintegration để nhận key từ pom) cần cấp key TEST
        // tại đây, trước khi Spring context / Hibernate khởi tạo converter.
        if (System.getProperty("credential.encryption.key") == null) {
            System.setProperty("credential.encryption.key",
                    "1BZektPnCRUvCIl2i+858x6Kd1AvJcplETzHgAoFt/8=");
        }

        POSTGRES.start();
        REDIS.start();
    }

    @DynamicPropertySource
    static void registerContainerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("app.redis.host", REDIS::getHost);
        registry.add("app.redis.port", () -> REDIS.getMappedPort(6379));
    }
}
