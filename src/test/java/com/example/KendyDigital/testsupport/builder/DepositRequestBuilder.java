package com.example.KendyDigital.testsupport.builder;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import org.springframework.test.util.ReflectionTestUtils;

import com.example.KendyDigital.model.deposit.DepositRequest;
import com.example.KendyDigital.model.deposit.DepositStatus;
import com.example.KendyDigital.model.user.UserAccount;

/**
 * Builder cho {@link DepositRequest} (phiếu nạp tiền) dùng trong test.
 *
 * <p>Entity không có setter (chỉ mutate qua phương thức nghiệp vụ) nên builder
 * dùng {@link ReflectionTestUtils} cho các trường kỹ thuật — pattern giống phần
 * setup BankTransaction trong test tích hoá hiện có.</p>
 */
public class DepositRequestBuilder {

    private static final AtomicLong SEQ = new AtomicLong(System.currentTimeMillis() % 1_000_000);

    private final DepositRequest deposit;

    public DepositRequestBuilder(UserAccount user) {
        long n = SEQ.incrementAndGet();
        this.deposit = new DepositRequest(
                "DEP" + n + UUID.randomUUID().toString().substring(0, 8).toUpperCase(),
                user,
                BigDecimal.valueOf(100_000).setScale(2, RoundingMode.HALF_UP),
                "TestBank",
                "1234567890",
                "TEST OWNER",
                "NAP TIEN DEP" + n,
                Instant.now().plus(Duration.ofMinutes(30)));
    }

    public static DepositRequestBuilder aDeposit(UserAccount user) {
        return new DepositRequestBuilder(user);
    }

    public DepositRequestBuilder withAmount(long amount) {
        return withAmount(BigDecimal.valueOf(amount));
    }

    public DepositRequestBuilder withAmount(BigDecimal amount) {
        ReflectionTestUtils.setField(this.deposit, "amount",
                amount.setScale(2, RoundingMode.HALF_UP));
        return this;
    }

    public DepositRequestBuilder withCode(String code) {
        ReflectionTestUtils.setField(this.deposit, "depositCode", code);
        return this;
    }

    public DepositRequestBuilder withStatus(DepositStatus status) {
        ReflectionTestUtils.setField(this.deposit, "status", status);
        return this;
    }

    public DepositRequestBuilder expiringIn(Duration duration) {
        ReflectionTestUtils.setField(this.deposit, "expiredAt", Instant.now().plus(duration));
        return this;
    }

    public DepositRequestBuilder expired() {
        ReflectionTestUtils.setField(this.deposit, "expiredAt", Instant.now().minus(Duration.ofMinutes(1)));
        return this;
    }

    public DepositRequestBuilder withId(Long id) {
        ReflectionTestUtils.setField(this.deposit, "id", id);
        return this;
    }

    public DepositRequest build() {
        return this.deposit;
    }
}
