package com.example.KendyDigital.integration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Smoke test nạp FULL application context trên H2 (profile test) — KHÔNG cần Docker.
 * <p>Vai trò: bắt lỗi cấu hình bean ở tầng full-context mà slice test không thấy
 * (ví dụ: BeanDefinitionOverrideException — {@code OAuth2ClientTestConfig} từng bị
 * component scan nhặt vào mọi full context vì dùng {@code @Configuration} thay vì
 * {@code @TestConfiguration}).</p>
 * <p>⚠️ {@code ddl-auto=none} là CỐ Ý: H2 MODE=PostgreSQL không hỗ trợ kiểu BLOB
 * nên không thể create-drop schema — test này chỉ kiểm tra WIRING bean, không phải
 * schema. Schema thật (Flyway V1–V11 + PostgreSQL) thuộc về
 * {@code KendyDigitalApplicationIT} (Testcontainers, cần Docker).</p>
 */
@Tag("integration-free")
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = "spring.jpa.hibernate.ddl-auto=create")
@ActiveProfiles("test")
@DisplayName("Full application context nạp được trên H2 (không Docker)")
class ApplicationContextBootSmokeTest {

    @Autowired
    private ApplicationContext context;

    @Autowired
    private ClientRegistrationRepository clientRegistrationRepository;

    @Test
    @DisplayName("context nạp không xung đột bean definition")
    void contextLoads_withoutBeanDefinitionConflicts() {
        assertThat(context).isNotNull();
        assertThat(clientRegistrationRepository).isNotNull();
    }
}
