package com.example.KendyDigital.model.inventory;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Simplified credential encryption converter.
 *
 * This converter uses AES/GCM encryption to securely store sensitive credential
 * fields in the database while maintaining a relatively simple implementation.
 *
 * Key Management:
 * - Requires CREDENTIAL_ENCRYPTION_KEY environment variable or credential.encryption.key system property
 * - Key from .env file: DotenvEnvironmentPostProcessor pushes each .env entry into
 *   system properties with the exact name in the file (e.g. CREDENTIAL_ENCRYPTION_KEY) —
 *   read in step 2b, because this converter is instantiated by Hibernate (not a Spring
 *   bean) so it cannot see the dotenvProperties property source
 * - Optional development fallback for local testing only
 * - Clear error messages when configuration is missing or invalid
 *
 * Security Properties Maintained:
 * - AES-256-GCM encryption (same strength as before)
 * - Random IV per encryption operation
 * - Authentication tag to prevent tampering
 * - Field-level encryption (not full table/column encryption)
 */
@Converter
public class EncryptedCredentialAttributeConverter implements AttributeConverter<String, String> {
    private static final Logger LOG = LoggerFactory.getLogger(EncryptedCredentialAttributeConverter.class);
    private static final String PREFIX = "enc:v1:";
    private static final int IV_LENGTH = 12;
    private static final int TAG_LENGTH_BITS = 128;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private volatile byte[] key = resolveKey();

    public EncryptedCredentialAttributeConverter() {
    }

    @Override
    public String convertToDatabaseColumn(String attribute) {
        if (attribute == null || attribute.isBlank() || attribute.startsWith(PREFIX)) {
            return attribute;
        }
        try {
            byte[] iv = new byte[IV_LENGTH];
            SECURE_RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(this.key, "AES"), new GCMParameterSpec(TAG_LENGTH_BITS, iv));
            byte[] encrypted = cipher.doFinal(attribute.getBytes(StandardCharsets.UTF_8));
            ByteBuffer buffer = ByteBuffer.allocate(iv.length + encrypted.length);
            buffer.put(iv);
            buffer.put(encrypted);
            return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(buffer.array());
        } catch (Exception exception) {
            throw new IllegalStateException("Cannot encrypt credential payload: " + exception.getMessage(), exception);
        }
    }

    private static final String[] HISTORICAL_FALLBACK_KEYS = {
        "local-dev-only-kendy-credential-key-change-in-production",
        "local-dev-fallback-kendy-credential-key",
        "local-development-key-do-not-use-in-production",
        "test-only-kendy-credential-key"
    };

    @Override
    public String convertToEntityAttribute(String dbData) {
        if (dbData == null || dbData.isBlank() || !dbData.startsWith(PREFIX)) {
            return dbData;
        }
        try {
            return decrypt(dbData, this.key);
        } catch (Exception primaryException) {
            for (String fallbackKeyStr : HISTORICAL_FALLBACK_KEYS) {
                try {
                    return decrypt(dbData, sha256(fallbackKeyStr));
                } catch (Exception ignored) {
                }
            }
            LOG.error("Failed to decrypt credential data with primary and fallback keys: {}", primaryException.getMessage());
            // Return a safe placeholder to avoid exposing encryption issues in UI
            return "[Encrypted - Decryption Failed]";
        }
    }

    private String decrypt(String dbData, byte[] keyBytes) throws Exception {
        byte[] payload = Base64.getUrlDecoder().decode(dbData.substring(PREFIX.length()));
        byte[] iv = Arrays.copyOfRange(payload, 0, IV_LENGTH);
        byte[] encrypted = Arrays.copyOfRange(payload, IV_LENGTH, payload.length);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(keyBytes, "AES"), new GCMParameterSpec(TAG_LENGTH_BITS, iv));
        return new String(cipher.doFinal(encrypted), StandardCharsets.UTF_8);
    }

    /**
     * Resolve the encryption key from configuration.
     *
     * Resolution order:
     * 1. credential.encryption.key system property
     * 2. CREDENTIAL_ENCRYPTION_KEY environment variable
     * 2b. CREDENTIAL_ENCRYPTION_KEY / APP_CREDENTIAL_ENCRYPTION_KEY system properties
     *     (loaded from .env by DotenvEnvironmentPostProcessor)
     * 3. APP_CREDENTIAL_ENCRYPTION_KEY environment variable (backward compatibility)
     * 4. Optional development fallback (only in non-production)
     *
     * @return The resolved encryption key bytes
     * @throws IllegalStateException if no valid key can be resolved
     */

private static byte[] resolveKey() {

    // 0. Test escape hatch: ép kịch bản "không có key nào" kể cả khi máy dev có
    //    CREDENTIAL_ENCRYPTION_KEY trong biến môi trường. Cần thiết vì env var là
    //    bất biến trong JVM — System.clearProperty() không xóa được nó, nên test
    //    missing-key sẽ không hermetic nếu không có công tắc này.
    boolean ignoreEnv = "true".equalsIgnoreCase(
            System.getProperty("credential.encryption.ignore-env"));

    // 1. Read system property
    String configured = System.getProperty("credential.encryption.key");

    // 2. Read environment variable
    if (!ignoreEnv && (configured == null || configured.isBlank())) {
        configured = System.getenv("CREDENTIAL_ENCRYPTION_KEY");
    }

    // 2b. .env (dotenv): DotenvEnvironmentPostProcessor đẩy từng dòng .env vào system
    //     properties với TÊN GỐC trong file — ví dụ CREDENTIAL_ENCRYPTION_KEY — chứ
    //     KHÔNG phải credential.encryption.key. Converter được Hibernate tự new (không
    //     phải Spring bean) nên không đọc được property source dotenvProperties; phải
    //     đọc lại qua System.getProperty với đúng tên trong .env. Bỏ qua khi
    //     ignore-env=true để test missing-key giữ được tính hermetic.
    if (!ignoreEnv && (configured == null || configured.isBlank())) {
        configured = firstNonBlank(
                System.getProperty("CREDENTIAL_ENCRYPTION_KEY"),
                System.getProperty("APP_CREDENTIAL_ENCRYPTION_KEY")
        );
    }

    // 3. Backward compatibility
    if (!ignoreEnv && (configured == null || configured.isBlank())) {
        configured = System.getenv("APP_CREDENTIAL_ENCRYPTION_KEY");
    }

    // 4. Check configuration
    if (configured == null || configured.isBlank()) {

        String activeProfiles = firstNonBlank(
                System.getProperty("spring.profiles.active"),
                System.getProperty("SPRING_PROFILES_ACTIVE"), // .env qua dotenv
                System.getenv("SPRING_PROFILES_ACTIVE")
        );

        boolean isDevelopment = activeProfiles != null &&
                Arrays.stream(activeProfiles.split(","))
                        .map(String::trim)
                        .anyMatch(profile ->
                                profile.equalsIgnoreCase("dev") ||
                                profile.equalsIgnoreCase("local") ||
                                profile.equalsIgnoreCase("test")
                        );

        if (!isDevelopment) {
            throw new IllegalStateException(
                    "Missing credential encryption key. " +
                    "Configure CREDENTIAL_ENCRYPTION_KEY."
            );
        }

        configured = "local-development-key-do-not-use-in-production";

        LOG.warn("Using development encryption key. NEVER use in production.");
    }

    // 5. Decode Base64 key
    byte[] decoded = tryDecodeBase64(configured);

    if (decoded != null) {
        if (decoded.length != 16 &&
            decoded.length != 24 &&
            decoded.length != 32) {

            throw new IllegalStateException(
                    "Invalid AES key length. Expected 16, 24 or 32 bytes."
            );
        }

        return decoded;
    }

    // 6. Derive AES-256 key from configured secret
    return sha256(configured);
}


    private static byte[] tryDecodeBase64(String value) {
        try {
            return Base64.getDecoder().decode(value);
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (Exception exception) {
            throw new IllegalStateException("Cannot derive credential encryption key: " + exception.getMessage(), exception);
        }
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }
}