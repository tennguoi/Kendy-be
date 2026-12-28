package com.example.KendyDigital.testsupport.builder;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import com.example.KendyDigital.model.catalog.ServiceItem;
import com.example.KendyDigital.model.coupon.Coupon;
import com.example.KendyDigital.model.coupon.CouponStatus;
import com.example.KendyDigital.model.coupon.CouponType;

/**
 * Builder cho {@link Coupon} dùng trong test.
 * Mặc định: PERCENT 10%, hạn dùng 1 tháng, không giới hạn số lượt.
 */
public class CouponBuilder {

    private static final AtomicLong SEQ = new AtomicLong(System.currentTimeMillis() % 1_000_000);

    private String code;
    private String name = "Test coupon";
    private CouponType type = CouponType.PERCENT;
    private BigDecimal value = BigDecimal.TEN;
    private BigDecimal maxDiscountAmount = null;
    private BigDecimal minOrderAmount = null;
    private Integer usageLimit = null;
    private Integer perUserLimit = null;
    private Instant startsAt = Instant.now().minusSeconds(60);
    private Instant endsAt = Instant.now().plusSeconds(3600);
    private ServiceItem service = null;
    private String adminNote = null;
    private CouponStatus status = CouponStatus.ACTIVE;

    public static CouponBuilder aCoupon() {
        return new CouponBuilder();
    }

    public CouponBuilder withCode(String code) {
        this.code = code;
        return this;
    }

    public CouponBuilder withUniqueCode(String prefix) {
        this.code = prefix + "-" + SEQ.incrementAndGet() + "-" + UUID.randomUUID().toString().substring(0, 6);
        return this;
    }

    public CouponBuilder percent(int percent) {
        this.type = CouponType.PERCENT;
        this.value = BigDecimal.valueOf(percent);
        return this;
    }

    public CouponBuilder fixed(long amount) {
        this.type = CouponType.FIXED_AMOUNT;
        this.value = BigDecimal.valueOf(amount).setScale(2, RoundingMode.HALF_UP);
        return this;
    }

    public CouponBuilder withMaxDiscount(long amount) {
        this.maxDiscountAmount = BigDecimal.valueOf(amount).setScale(2, RoundingMode.HALF_UP);
        return this;
    }

    public CouponBuilder withMinOrderAmount(long amount) {
        this.minOrderAmount = BigDecimal.valueOf(amount).setScale(2, RoundingMode.HALF_UP);
        return this;
    }

    public CouponBuilder withUsageLimit(int usageLimit) {
        this.usageLimit = usageLimit;
        return this;
    }

    public CouponBuilder withPerUserLimit(int perUserLimit) {
        this.perUserLimit = perUserLimit;
        return this;
    }

    public CouponBuilder expired() {
        this.startsAt = Instant.now().minusSeconds(7200);
        this.endsAt = Instant.now().minusSeconds(3600);
        return this;
    }

    public CouponBuilder notStartedYet() {
        this.startsAt = Instant.now().plusSeconds(3600);
        this.endsAt = Instant.now().plusSeconds(7200);
        return this;
    }

    public CouponBuilder disabled() {
        this.status = CouponStatus.DISABLED;
        return this;
    }

    public CouponBuilder forService(ServiceItem service) {
        this.service = service;
        return this;
    }

    public Coupon build() {
        Coupon coupon = new Coupon(code, name, type, value, maxDiscountAmount,
                minOrderAmount, usageLimit, perUserLimit, startsAt, endsAt, service, adminNote);
        if (status == CouponStatus.DISABLED) {
            coupon.disable();
        }
        return coupon;
    }
}
