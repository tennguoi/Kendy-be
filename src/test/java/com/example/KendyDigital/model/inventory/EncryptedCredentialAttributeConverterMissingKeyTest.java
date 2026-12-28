package com.example.KendyDigital.model.inventory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Test for missing encryption key scenario.
 *
 * This test verifies that the converter throws an appropriate exception
 * when no encryption key is configured and no development fallback applies.
 */
class EncryptedCredentialAttributeConverterMissingKeyTest {

    @BeforeEach
    void clearKeyAndProfiles() {
        // Clear any existing key configuration
        System.clearProperty("credential.encryption.key");
        System.clearProperty("CREDENTIAL_ENCRYPTION_KEY");
        System.clearProperty("APP_CREDENTIAL_ENCRYPTION_KEY");
        // Clear active profiles to avoid triggering development fallback
        System.clearProperty("spring.profiles.active");
        System.clearProperty("SPRING_PROFILES_ACTIVE");
        System.clearProperty("app.security.credential-encryption-key");
        System.setProperty("credential.encryption.ignore-env", "true");
    }

    @AfterEach
    void restoreTestKey() {
        // Restore a test key so other tests aren't affected
        System.setProperty("credential.encryption.key", "test-restoration-key");
        System.clearProperty("credential.encryption.ignore-env");
    }

    @Test
    void missingKeyThrowsExceptionWhenNoProfilesActive() {
        // Given/When/Then
        // Lưu ý hermetic: ignore-env=true chặn env CREDENTIAL_ENCRYPTION_KEY trên máy dev
        // (System.clearProperty KHÔNG xóa được env var — chỉ xóa system property).
        assertThrows(IllegalStateException.class, () -> {
            new EncryptedCredentialAttributeConverter();
        }, () -> "Converter phải fail khi thiếu key — state lúc fail: "
                + "key=" + System.getProperty("credential.encryption.key")
                + ", ignoreEnv=" + System.getProperty("credential.encryption.ignore-env")
                + ", profilesProp=" + System.getProperty("spring.profiles.active")
                + ", profilesEnv=" + System.getenv("SPRING_PROFILES_ACTIVE")
                + ", keyEnv=" + System.getenv("CREDENTIAL_ENCRYPTION_KEY"));
    }

    @Test
    void developmentFallbackUsedWhenTestProfileActive() {
        // Given
        System.setProperty("spring.profiles.active", "test");
        System.clearProperty("credential.encryption.key");
        System.clearProperty("CREDENTIAL_ENCRYPTION_KEY");
        System.clearProperty("APP_CREDENTIAL_ENCRYPTION_KEY");

        // When
        EncryptedCredentialAttributeConverter converter = new EncryptedCredentialAttributeConverter();

        // Then - should not throw exception, should use development key
        assertNotNull(converter);

        // Test that it actually works
        String testValue = "test-value";
        String encrypted = converter.convertToDatabaseColumn(testValue);
        String decrypted = converter.convertToEntityAttribute(encrypted);
        assertEquals(testValue, decrypted);

        // Clean up
        System.clearProperty("spring.profiles.active");
    }
}