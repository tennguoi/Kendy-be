package com.example.KendyDigital.integration;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.springframework.boot.testcontainers.service.connection.ServiceConnection;

import com.example.KendyDigital.testsupport.annotation.IntegrationTest;

/**
 * Class cha cho MỌI test tích hoá (`*IT`).
 *
 * <p>Khởi động 1 PostgreSQL 17 + 1 Redis 7 thật (Testcontainers) và chạy full
 * Spring context với profile {@code integration}:</p>
 * <ul>
 *   <li>Flyway bật → migration V1–V11 chạy thật trên PostgreSQL (trái tim của tầng này).</li>
 *   <li>{@code ddl-auto=validate} → Hibernate chỉ kiểm tra schema, không tự tạo.</li>
 *   <li>Datasource/Redis inject tự động qua {@code @ServiceConnection}.</li>
 *   <li>Tag {@code integration} (kế thừa từ {@link IntegrationTest}) để Failsafe chọn đúng tầng.</li>
 * </ul>
 *
 * <p>Chạy bằng: {@code mvn verify -Pintegration} (cần Docker — Jenkins/local có Docker).
 * {@code withReuse(true)} giúp tái dùng container giữa các lần chạy local.</p>
 */
@IntegrationTest
@Testcontainers
public abstract class AbstractIntegrationIT {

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
    }

    @org.testcontainers.junit.jupiter.Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:17-alpine")
                    .withReuse(true);

    @org.testcontainers.junit.jupiter.Container
    @ServiceConnection(name = "redis")
    static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
                    .withExposedPorts(6379)
                    .withReuse(true);
}
