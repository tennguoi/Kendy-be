package com.example.KendyDigital.testsupport.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.junit.jupiter.api.Tag;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/**
 * Annotation tổng hợp cho tầng INTEGRATION (Testcontainers).
 *
 * <p>Mọi class *IT nên extends {@code AbstractIntegrationIT} — hoặc nếu cần tự
 * cấu hình, annotate trực tiếp bằng annotation này. Test mang tag
 * {@code integration} để Failsafe (-Pintegration) chọn đúng tầng.</p>
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Inherited
@Tag("integration")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("integration")
public @interface IntegrationTest {
}
