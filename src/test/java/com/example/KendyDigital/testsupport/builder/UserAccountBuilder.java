package com.example.KendyDigital.testsupport.builder;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import com.example.KendyDigital.model.user.UserAccount;
import com.example.KendyDigital.model.user.UserRole;
import com.example.KendyDigital.model.user.UserStatus;

/**
 * Builder cho {@link UserAccount} dùng trong test.
 *
 * <p>Mỗi instance có email/username duy nhất (UUID) để các test không phụ thuộc
 * dữ liệu chung. Dùng trong unit test (new object, không persist) lẫn IT.</p>
 */
public class UserAccountBuilder {

    private static final AtomicLong SEQ = new AtomicLong(System.currentTimeMillis() % 1_000_000);

    /** BCrypt hash hợp lệ (của chuỗi "password") — an toàn khi test dùng PasswordEncoder thật. */
    public static final String DEFAULT_PASSWORD_HASH =
            "$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy";

    private final UserAccount user;

    public UserAccountBuilder() {
        long n = SEQ.incrementAndGet();
        this.user = new UserAccount(
                "user-" + n,
                "user-" + n + "-" + UUID.randomUUID() + "@test.local",
                null,
                DEFAULT_PASSWORD_HASH);
        this.user.setStatus(UserStatus.ACTIVE);
        this.user.setBalance(BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP));
    }

    public static UserAccountBuilder aUser() {
        return new UserAccountBuilder();
    }

    public UserAccountBuilder withName(String name) {
        this.user.setName(name);
        return this;
    }

    public UserAccountBuilder withEmail(String email) {
        this.user.setEmail(email);
        return this;
    }

    public UserAccountBuilder withPasswordHash(String passwordHash) {
        this.user.setPasswordHash(passwordHash);
        return this;
    }

    public UserAccountBuilder withId(Long id) {
        this.user.setId(id);
        return this;
    }

    public UserAccountBuilder withBalance(BigDecimal balance) {
        this.user.setBalance(balance == null ? BigDecimal.ZERO : balance.setScale(2, RoundingMode.HALF_UP));
        return this;
    }

    public UserAccountBuilder withBalance(long balance) {
        return withBalance(BigDecimal.valueOf(balance));
    }

    public UserAccountBuilder withStatus(UserStatus status) {
        this.user.setStatus(status);
        return this;
    }

    public UserAccountBuilder withRole(UserRole role) {
        this.user.setRole(role);
        return this;
    }

    public UserAccountBuilder frozen(String reason) {
        this.user.freezeWallet(reason, 1L);
        return this;
    }

    public UserAccountBuilder withTwoFactor(String secret) {
        this.user.enableTwoFactor(secret, null);
        return this;
    }

    /** Trạng thái không ACTIVE (LOCKED) — code thật không có UserStatus.INACTIVE. */
    public UserAccountBuilder inactive() {
        return withStatus(UserStatus.LOCKED);
    }

    public UserAccountBuilder locked() {
        return withStatus(UserStatus.LOCKED);
    }

    public UserAccount build() {
        return this.user;
    }
}
