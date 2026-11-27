package com.example.KendyDigital.service.product_inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mockito;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import com.example.KendyDigital.common.ClientIpResolver;
import com.example.KendyDigital.dto.coupon.AppliedCoupon;
import com.example.KendyDigital.dto.coupon.request.CouponValidationRequest;
import com.example.KendyDigital.dto.coupon.request.UpsertCouponRequest;
import com.example.KendyDigital.model.catalog.ServiceItem;
import com.example.KendyDigital.model.catalog.ServiceStatus;
import com.example.KendyDigital.model.catalog.ServiceType;
import com.example.KendyDigital.model.coupon.Coupon;
import com.example.KendyDigital.model.coupon.CouponStatus;
import com.example.KendyDigital.model.coupon.CouponType;
import com.example.KendyDigital.model.order.OrderRecord;
import com.example.KendyDigital.model.security.SecurityEventType;
import com.example.KendyDigital.model.security.SecuritySeverity;
import com.example.KendyDigital.model.user.UserAccount;
import com.example.KendyDigital.repository.CouponRedemptionRepository;
import com.example.KendyDigital.repository.CouponRepository;
import com.example.KendyDigital.repository.ServiceItemRepository;
import com.example.KendyDigital.service.audit.AuditService;
import com.example.KendyDigital.service.product_inventory.helper.CouponRedisService;
import com.example.KendyDigital.service.product_inventory.impl.CouponServiceImpl;
import com.example.KendyDigital.service.security.monitor.SecuritySignal;
import com.example.KendyDigital.service.security.monitor.SecuritySignalService;
import com.example.KendyDigital.testsupport.builder.CouponBuilder;
import com.example.KendyDigital.testsupport.builder.UserAccountBuilder;

/**
 * Unit test {@link CouponServiceImpl} — validate/tạo/áp dụng/ghi nhận coupon.
 * <p>Lưu ý: service KHÔNG dùng error code dạng COUPON_EXPIRED... mà trả
 * {@link ResponseStatusException} (409) kèm thông điệp — test bám theo thông điệp thật.</p>
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("CouponServiceImpl — vòng đời coupon")
class CouponServiceImplTest {

    private static final Long USER_ID = 7L;
    private static final Long ADMIN_ID = 1L;
    private static final String CLIENT_IP = "203.0.113.9";

    @Mock
    private CouponRepository couponRepository;
    @Mock
    private CouponRedemptionRepository couponRedemptionRepository;
    @Mock
    private ServiceItemRepository serviceItemRepository;
    @Mock
    private AuditService auditService;
    @Mock
    private CouponRedisService couponRedisService;
    @Mock
    private SecuritySignalService securitySignalService;
    @Mock
    private ClientIpResolver clientIpResolver;

    @InjectMocks
    private CouponServiceImpl couponService;

    private ServiceItem service;

    @BeforeEach
    void setUp() {
        service = aService("100000");
        Mockito.lenient().when(couponRedisService.fastCheckAvailable(anyString(), any())).thenReturn(true);
    }

    // ---------- helpers ----------

    private static ServiceItem aService(String price) {
        ServiceItem item = new ServiceItem("Dịch vụ test", "slug-" + UUID.randomUUID(), null, null,
                new BigDecimal(price), ServiceType.MANUAL, ServiceStatus.ACTIVE);
        item.setId(1L);
        return item;
    }

    private static UserAccount aUser() {
        return UserAccountBuilder.aUser().withId(USER_ID).build();
    }

    private CouponValidationRequest aValidationRequest(String couponCode) {
        return new CouponValidationRequest(service.getPublicId(), couponCode);
    }

    private UpsertCouponRequest anUpsertRequest(String code, CouponStatus status, Integer usageLimit) {
        return new UpsertCouponRequest(code, "Coupon test", CouponType.PERCENT, BigDecimal.TEN,
                null, null, usageLimit, null, null, null, status, null, null);
    }

    /** Stub truy vấn service + coupon cho luồng validate. */
    private void givenCouponFound(Coupon coupon) {
        given(serviceItemRepository.findByPublicId(service.getPublicId())).willReturn(Optional.of(service));
        given(couponRepository.findByCodeIgnoreCase(coupon.getCode())).willReturn(Optional.of(coupon));
        given(couponRedisService.fastCheckAvailable(coupon.getCode(), USER_ID)).willReturn(true);
    }

    private void givenCouponAvailableForPurchase(Coupon coupon) {
        given(couponRepository.findByCodeIgnoreCase(coupon.getCode())).willReturn(Optional.of(coupon));
    }

    // Chú ý: không có setter cho usedCount → mô phỏng "hết lượt" bằng usageLimit = 0
    // (điều kiện thật trong code là usedCount >= usageLimit).

    @Nested
    @DisplayName(" khi VALIDATE coupon ")
    class Validate {

        @Test
        @DisplayName("coupon hợp lệ → valid=true, mã được chuẩn hoá IN HOA, tính đúng discount/payable")
        void returnsValidResponse_whenCouponApplicable() {
            // given
            Coupon coupon = CouponBuilder.aCoupon().withUniqueCode("TEST").percent(10).build();
            givenCouponFound(coupon);
            // mã gửi xuống thường là chữ thường + khoảng trắng (từ client)
            CouponValidationRequest request = aValidationRequest("  " + coupon.getCode().toLowerCase(Locale.ROOT) + " ");

            // when
            var response = couponService.validate(USER_ID, request);

            // then
            assertThat(response.valid()).isTrue();
            assertThat(response.couponCode()).isEqualTo(coupon.getCode());
            assertThat(response.message()).isEqualTo("Coupon applied");
            assertThat(response.originalAmount()).isEqualByComparingTo("100000.00");
            assertThat(response.discountAmount()).isEqualByComparingTo("10000.00");
            assertThat(response.payableAmount()).isEqualByComparingTo("90000.00").hasScaleOf(2);
        }

        @Test
        @DisplayName("Redis fast-check báo hết hàng/hết lượt user → trả invalid, không truy vấn DB")
        void returnsInvalid_whenRedisFastCheckRejects() {
            // given
            given(serviceItemRepository.findByPublicId(service.getPublicId())).willReturn(Optional.of(service));
            given(couponRedisService.fastCheckAvailable("TEST-1", USER_ID)).willReturn(false);

            // when
            var response = couponService.validate(USER_ID, aValidationRequest(" test-1 "));

            // then
            assertThat(response.valid()).isFalse();
            assertThat(response.message()).isEqualTo("Coupon usage limit reached");
            assertThat(response.discountAmount()).isEqualByComparingTo(BigDecimal.ZERO);
            verifyNoInteractions(couponRepository);
        }

        @Test
        @DisplayName("coupon không tồn tại → trả invalid 'Coupon not found'")
        void returnsInvalid_whenCouponNotFound() {
            // given
            given(serviceItemRepository.findByPublicId(service.getPublicId())).willReturn(Optional.of(service));
            given(couponRepository.findByCodeIgnoreCase("GHOST-CODE")).willReturn(Optional.empty());

            // when
            var response = couponService.validate(USER_ID, aValidationRequest("ghost-code"));

            // then
            assertThat(response.valid()).isFalse();
            assertThat(response.message()).isEqualTo("Coupon not found");
        }

        @Test
        @DisplayName("service không tồn tại → 404 (ngoài khối catch, ném thẳng)")
        void throwsNotFound_whenServiceNotFound() {
            // given
            given(serviceItemRepository.findByPublicId(service.getPublicId())).willReturn(Optional.empty());

            // when/then
            assertThatThrownBy(() -> couponService.validate(USER_ID, aValidationRequest("ANY")))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND))
                    .hasMessageContaining("Service not found");
        }

        @Test
        @DisplayName("coupon đã hết hạn → 'Coupon has expired'")
        void returnsInvalid_whenCouponExpired() {
            // given
            Coupon coupon = CouponBuilder.aCoupon().withUniqueCode("TEST").expired().build();
            givenCouponFound(coupon);

            // when
            var response = couponService.validate(USER_ID, aValidationRequest(coupon.getCode()));

            // then
            assertThat(response.valid()).isFalse();
            assertThat(response.message()).isEqualTo("Coupon has expired");
        }

        @Test
        @DisplayName("coupon chưa bắt đầu → 'Coupon is not active yet'")
        void returnsInvalid_whenCouponNotStartedYet() {
            // given
            Coupon coupon = CouponBuilder.aCoupon().withUniqueCode("TEST").notStartedYet().build();
            givenCouponFound(coupon);

            // when
            var response = couponService.validate(USER_ID, aValidationRequest(coupon.getCode()));

            // then
            assertThat(response.valid()).isFalse();
            assertThat(response.message()).isEqualTo("Coupon is not active yet");
        }

        @Test
        @DisplayName("coupon bị DISABLE → 'Coupon is disabled'")
        void returnsInvalid_whenCouponDisabled() {
            // given
            Coupon coupon = CouponBuilder.aCoupon().withUniqueCode("TEST").disabled().build();
            givenCouponFound(coupon);

            // when
            var response = couponService.validate(USER_ID, aValidationRequest(coupon.getCode()));

            // then
            assertThat(response.valid()).isFalse();
            assertThat(response.message()).isEqualTo("Coupon is disabled");
        }

        @Test
        @DisplayName("coupon giới hạn cho service khác → 'Coupon does not apply to this service'")
        void returnsInvalid_whenCouponBoundToAnotherService() {
            // given
            ServiceItem otherService = aService("50000");
            otherService.setId(2L);
            Coupon coupon = CouponBuilder.aCoupon().withUniqueCode("TEST").forService(otherService).build();
            givenCouponFound(coupon);

            // when
            var response = couponService.validate(USER_ID, aValidationRequest(coupon.getCode()));

            // then
            assertThat(response.valid()).isFalse();
            assertThat(response.message()).isEqualTo("Coupon does not apply to this service");
        }

        @ParameterizedTest(name = "[{index}] giá đơn = {0} < minimum 100000 → từ chối")
        @ValueSource(strings = {"0.01", "99999.99"})
        @DisplayName("giá đơn dưới minOrderAmount → 'Order amount is below coupon minimum'")
        void returnsInvalid_whenAmountBelowMinimum(String amount) {
            // given
            Coupon coupon = CouponBuilder.aCoupon().withUniqueCode("TEST")
                    .percent(10)
                    .withMinOrderAmount(100_000)
                    .build();
            service.updatePrice(new BigDecimal(amount));
            givenCouponFound(coupon);

            // when
            var response = couponService.validate(USER_ID, aValidationRequest(coupon.getCode()));

            // then
            assertThat(response.valid()).isFalse();
            assertThat(response.message()).isEqualTo("Order amount is below coupon minimum");
        }

        @Test
        @DisplayName("giá đơn ĐÚNG BẰNG minOrderAmount (biên dưới) → vẫn hợp lệ")
        void returnsValid_whenAmountExactlyAtMinimum() {
            // given
            Coupon coupon = CouponBuilder.aCoupon().withUniqueCode("TEST")
                    .percent(10)
                    .withMinOrderAmount(100_000)
                    .build();
            givenCouponFound(coupon); // service price = 100000

            // when
            var response = couponService.validate(USER_ID, aValidationRequest(coupon.getCode()));

            // then
            assertThat(response.valid()).isTrue();
        }

        @Test
        @DisplayName("coupon hết lượt toàn cục (usedCount >= usageLimit) → 'Coupon usage limit reached'")
        void returnsInvalid_whenGlobalUsageLimitReached() {
            // given — usedCount mặc định 0, usageLimit 0 mô phỏng lượt đã cạn
            Coupon coupon = CouponBuilder.aCoupon().withUniqueCode("TEST").withUsageLimit(0).build();
            givenCouponFound(coupon);

            // when
            var response = couponService.validate(USER_ID, aValidationRequest(coupon.getCode()));

            // then
            assertThat(response.valid()).isFalse();
            assertThat(response.message()).isEqualTo("Coupon usage limit reached");
        }

        @Test
        @DisplayName("user đã dùng đủ perUserLimit → 'Coupon user limit reached'")
        void returnsInvalid_whenPerUserLimitReached() {
            // given
            Coupon coupon = CouponBuilder.aCoupon().withUniqueCode("TEST").withPerUserLimit(1).build();
            givenCouponFound(coupon);
            given(couponRedemptionRepository.countByCoupon_IdAndUser_Id(any(), any())).willReturn(1L);

            // when
            var response = couponService.validate(USER_ID, aValidationRequest(coupon.getCode()));

            // then
            assertThat(response.valid()).isFalse();
            assertThat(response.message()).isEqualTo("Coupon user limit reached");
        }
    }

    @Nested
    @DisplayName(" khi TÍNH SỐ TIỀN giảm giá ")
    class DiscountCalculation {

        @ParameterizedTest(name = "[{index}] giảm {0}% trên {1} → discount {2}")
        @CsvSource({
                "10, 100000, 10000.00",
                "10, 123.45, 12.35",   // làm tròn HALF_UP: 12.345 → 12.35
                "33, 100, 33.00",
                "15, 200.00, 30.00"
        })
        @DisplayName("tính % giảm giá đúng, làm tròn scale 2 HALF_UP")
        void computesPercentDiscountCorrectly(int percent, String orderAmount, String expectedDiscount) {
            // given
            Coupon coupon = CouponBuilder.aCoupon().withUniqueCode("TEST").percent(percent).build();
            givenCouponAvailableForPurchase(coupon);
            UserAccount user = aUser();

            // when
            AppliedCoupon applied = couponService.applyForPurchase(user, service,
                    new BigDecimal(orderAmount), coupon.getCode());

            // then
            assertThat(applied.coupon()).isSameAs(coupon);
            assertThat(applied.discountAmount()).isEqualByComparingTo(expectedDiscount);
            assertThat(applied.payableAmount())
                    .isEqualByComparingTo(new BigDecimal(orderAmount).subtract(new BigDecimal(expectedDiscount)));
        }

        @ParameterizedTest(name = "[{index}] {0}% trên {1}, cap {2} → discount {3}")
        @CsvSource({
                "20, 400000, 50000, 50000.00",  // 80.000 vượt cap → cắt còn 50.000
                "20, 250000, 50000, 50000.00",  // đúng bằng cap
                "20, 100000, 50000, 20000.00"   // dưới cap → giữ nguyên
        })
        @DisplayName("giảm % bị chặn bởi maxDiscountAmount (cap)")
        void capsPercentDiscountAtMaxDiscountAmount(int percent, String orderAmount,
                long maxDiscount, String expectedDiscount) {
            // given
            Coupon coupon = CouponBuilder.aCoupon().withUniqueCode("TEST")
                    .percent(percent)
                    .withMaxDiscount(maxDiscount)
                    .build();
            givenCouponAvailableForPurchase(coupon);
            UserAccount user = aUser();

            // when
            AppliedCoupon applied = couponService.applyForPurchase(user, service,
                    new BigDecimal(orderAmount), coupon.getCode());

            // then
            assertThat(applied.discountAmount()).isEqualByComparingTo(expectedDiscount);
        }

        @ParameterizedTest(name = "[{index}] cố định {0} trên đơn {1} → discount {2}")
        @CsvSource({
                "50000, 200000, 50000.00",
                "99999, 1000000, 99999.00"
        })
        @DisplayName("tính đúng số tiền giảm cố định (FIXED_AMOUNT)")
        void computesFixedDiscountCorrectly(long fixedValue, String orderAmount, String expectedDiscount) {
            // given
            Coupon coupon = CouponBuilder.aCoupon().withUniqueCode("TEST").fixed(fixedValue).build();
            givenCouponAvailableForPurchase(coupon);
            UserAccount user = aUser();

            // when
            AppliedCoupon applied = couponService.applyForPurchase(user, service,
                    new BigDecimal(orderAmount), coupon.getCode());

            // then
            assertThat(applied.discountAmount()).isEqualByComparingTo(expectedDiscount);
        }

        @Test
        @DisplayName("discount phủ kín đơn (payable = 0) → 409 'Coupon discount cannot cover the full order amount'")
        void throwsConflict_whenDiscountCoversEntireAmount() {
            // given — fixed 100.000 trên đơn 50.000: discount bị cắt về 50.000 → payable = 0
            Coupon coupon = CouponBuilder.aCoupon().withUniqueCode("TEST").fixed(100_000).build();
            givenCouponAvailableForPurchase(coupon);
            UserAccount user = aUser();

            // when/then
            assertThatThrownBy(() -> couponService.applyForPurchase(user, service,
                    new BigDecimal("50000"), coupon.getCode()))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
                    .hasMessageContaining("Coupon discount cannot cover the full order amount");
        }
    }

    @Nested
    @DisplayName(" khi CHUẨN HOÁ mã (normalizeCode) ")
    class NormalizeCode {

        @ParameterizedTest(name = "[{index}] \"{0}\" → \"{1}\"")
        @CsvSource({
                "'  summer-2026 ', SUMMER-2026",
                "'abc', ABC",
                "'Ab9 x', AB9 X"
        })
        @DisplayName("normalizeCode static: trim khoảng trắng + IN HOA")
        void trimsAndUppercasesCode(String raw, String expected) {
            assertThat(Coupon.normalizeCode(raw)).isEqualTo(expected);
        }

        @ParameterizedTest
        @NullSource
        @DisplayName("normalizeCode(null) → null")
        void returnsNull_whenCodeIsNull(String raw) {
            assertThat(Coupon.normalizeCode(raw)).isNull();
        }
    }

    @Nested
    @DisplayName(" khi ADMIN TẠO coupon ")
    class Create {

        @Test
        @DisplayName("code đã tồn tại (so sánh sau normalize) → 409 CONFLICT")
        void returnsConflict_whenCodeAlreadyExists() {
            // given
            given(couponRepository.existsByCodeIgnoreCase("TEST-1")).willReturn(true);

            // when/then
            assertThatThrownBy(() -> couponService.create(ADMIN_ID, anUpsertRequest(" test-1 ", CouponStatus.ACTIVE, null)))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
                    .hasMessageContaining("Coupon code already exists");

            verify(couponRepository, never()).save(any());
            verifyNoInteractions(auditService, couponRedisService);
        }

        @Test
        @DisplayName("tạo thành công có usageLimit → đồng bộ tồn kho Redis + ghi audit")
        void syncsRedisStock_andWritesAudit_whenCreatedWithUsageLimit() {
            // given
            given(couponRepository.existsByCodeIgnoreCase("TEST-2")).willReturn(false);
            given(couponRepository.save(any(Coupon.class))).willAnswer(invocation -> invocation.getArgument(0));

            // when
            var response = couponService.create(ADMIN_ID, anUpsertRequest(" test-2 ", CouponStatus.ACTIVE, 2));

            // then
            assertThat(response.code()).isEqualTo("TEST-2");
            assertThat(response.usageLimit()).isEqualTo(2);
            verify(couponRedisService).syncCoupon("TEST-2", 2, true);
            verify(auditService).recordAdmin(eq(ADMIN_ID), eq("COUPON_CREATED"), eq("COUPON"),
                    isNull(), contains("code=TEST-2"));
        }

        @Test
        @DisplayName("tạo ở trạng thái DISABLED → sync Redis stock = 0, status DISABLED")
        void syncsZeroStock_whenCreatedDisabled() {
            // given
            given(couponRepository.existsByCodeIgnoreCase("TEST-3")).willReturn(false);
            given(couponRepository.save(any(Coupon.class))).willAnswer(invocation -> invocation.getArgument(0));

            // when
            var response = couponService.create(ADMIN_ID, anUpsertRequest("test-3", CouponStatus.DISABLED, 2));

            // then
            assertThat(response.status()).isEqualTo(CouponStatus.DISABLED);
            verify(couponRedisService).syncCoupon("TEST-3", 0, false);
        }

        @Test
        @DisplayName("không đặt usageLimit → không đụng tới Redis stock")
        void doesNotTouchRedis_whenNoUsageLimit() {
            // given
            given(couponRepository.existsByCodeIgnoreCase("TEST-4")).willReturn(false);
            given(couponRepository.save(any(Coupon.class))).willAnswer(invocation -> invocation.getArgument(0));

            // when
            couponService.create(ADMIN_ID, anUpsertRequest("test-4", CouponStatus.ACTIVE, null));

            // then
            verify(couponRedisService, never()).syncCoupon(any(), anyInt(), anyBoolean());
            verify(couponRedisService, never()).evictCoupon(any());
        }
    }

    @Nested
    @DisplayName(" khi ÁP coupon vào đơn hàng (applyForPurchase) ")
    class ApplyForPurchase {

        @Test
        @DisplayName("mã rỗng/blank → mua không coupon, không đụng DB hay Redis")
        void skipsCoupon_whenCodeIsBlank() {
            // when
            AppliedCoupon applied = couponService.applyForPurchase(aUser(), service, new BigDecimal("100000"), "   ");

            // then
            assertThat(applied.coupon()).isNull();
            assertThat(applied.discountAmount()).isEqualByComparingTo(BigDecimal.ZERO);
            assertThat(applied.payableAmount()).isEqualByComparingTo("100000.00");
            assertThat(applied.acquiredFromRedis()).isFalse();
            verifyNoInteractions(couponRepository, couponRedisService);
        }

        @Test
        @DisplayName("coupon không tồn tại → 404 'Coupon not found'")
        void throwsNotFound_whenCouponMissing() {
            // given
            given(couponRepository.findByCodeIgnoreCase("GHOST")).willReturn(Optional.empty());

            // when/then
            assertThatThrownBy(() -> couponService.applyForPurchase(aUser(), service,
                    new BigDecimal("100000"), "ghost"))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND))
                    .hasMessageContaining("Coupon not found");
        }

        @Test
        @DisplayName("Redis gate giữ chỗ thành công → acquiredFromRedis=true với remaining đúng từ DB")
        void claimsRedisStock_onSuccess() {
            // given
            Coupon coupon = CouponBuilder.aCoupon().withUniqueCode("TEST")
                    .withUsageLimit(2).withPerUserLimit(1).build();
            givenCouponAvailableForPurchase(coupon);
            UserAccount user = aUser();
            given(couponRedisService.tryAcquire(coupon.getCode(), USER_ID, 2, 1, 2))
                    .willReturn(CouponRedisService.AcquireResult.SUCCESS);

            // when
            AppliedCoupon applied = couponService.applyForPurchase(user, service,
                    new BigDecimal("100000"), coupon.getCode());

            // then
            assertThat(applied.acquiredFromRedis()).isTrue();
            assertThat(applied.discountAmount()).isEqualByComparingTo("10000.00");
        }

        @ParameterizedTest(name = "[{index}] Redis trả {0} → 409")
        @EnumSource(value = CouponRedisService.AcquireResult.class,
                names = {"OUT_OF_STOCK", "USER_LIMIT_EXCEEDED"})
        @DisplayName("Redis gate từ chối (hết kho / vượt giới hạn user) → 409, không trả coupon")
        void throwsConflict_whenRedisGateRejects(CouponRedisService.AcquireResult gateResult) {
            // given
            Coupon coupon = CouponBuilder.aCoupon().withUniqueCode("TEST")
                    .withUsageLimit(2).withPerUserLimit(1).build();
            givenCouponAvailableForPurchase(coupon);
            UserAccount user = aUser();
            given(couponRedisService.tryAcquire(any(), any(), any(), any(), anyInt())).willReturn(gateResult);
            String expectedMessage = gateResult == CouponRedisService.AcquireResult.OUT_OF_STOCK
                    ? "Coupon usage limit reached"
                    : "Coupon user limit reached";

            // when/then
            assertThatThrownBy(() -> couponService.applyForPurchase(user, service,
                    new BigDecimal("100000"), coupon.getCode()))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
                    .hasMessageContaining(expectedMessage);

            verify(couponRedisService, never()).release(any(), any(), any(), any());
        }
    }

    @Nested
    @DisplayName(" khi GHI NHẬN sử dụng coupon cho đơn (redeemForOrder) ")
    class RedeemForOrder {

        private AppliedCoupon anAppliedCoupon(Coupon coupon, boolean acquiredFromRedis) {
            return new AppliedCoupon(coupon, new BigDecimal("100000.00"),
                    new BigDecimal("10000.00"), new BigDecimal("90000.00"), acquiredFromRedis);
        }

        private OrderRecord anOrder(UserAccount user) {
            return new OrderRecord("ORD-" + UUID.randomUUID(), user, service,
                    new BigDecimal("90000.00"), null, null);
        }

        @Test
        @DisplayName("không có coupon áp dụng → no-op, không đụng gì cả")
        void doesNothing_whenNoCouponApplied() {
            // when
            couponService.redeemForOrder(aUser(), anOrder(aUser()), null);

            // then
            verifyNoInteractions(couponRepository, couponRedemptionRepository, auditService, securitySignalService);
        }

        @Test
        @DisplayName("đơn đã redeem trước đó → bỏ qua (idempotent), không cộng lượt lần 2")
        void isIdempotent_perOrder() {
            // given
            Coupon coupon = CouponBuilder.aCoupon().withUniqueCode("TEST").build();
            OrderRecord order = anOrder(aUser());
            given(couponRedemptionRepository.existsByOrder_Id(any())).willReturn(true);

            // when
            couponService.redeemForOrder(aUser(), order, anAppliedCoupon(coupon, true));

            // then
            verify(couponRepository, never()).atomicIncrementUsage(any());
            verify(couponRedemptionRepository, never()).save(any());
            verifyNoInteractions(auditService, securitySignalService);
        }

        @Test
        @DisplayName("redeem thành công: atomicIncrementUsage + lưu redemption + audit + signal COUPON_ABUSE")
        void recordsRedemption_auditAndAbuseSignal() {
            // given
            Coupon coupon = CouponBuilder.aCoupon().withUniqueCode("TEST").percent(10).build();
            UserAccount user = aUser();
            OrderRecord order = anOrder(user);
            given(couponRedemptionRepository.existsByOrder_Id(any())).willReturn(false);
            given(couponRepository.atomicIncrementUsage(any())).willReturn(1);
            given(clientIpResolver.resolveCurrent()).willReturn(CLIENT_IP);

            // when
            couponService.redeemForOrder(user, order, anAppliedCoupon(coupon, true));

            // then — bản ghi redemption đúng tiền
            ArgumentCaptor<com.example.KendyDigital.model.coupon.CouponRedemption> redemptionCaptor =
                    ArgumentCaptor.forClass(com.example.KendyDigital.model.coupon.CouponRedemption.class);
            verify(couponRedemptionRepository).save(redemptionCaptor.capture());
            assertThat(redemptionCaptor.getValue().getCoupon()).isSameAs(coupon);
            assertThat(redemptionCaptor.getValue().getOrder()).isSameAs(order);
            assertThat(redemptionCaptor.getValue().getDiscountAmount()).isEqualByComparingTo("10000.00");
            assertThat(redemptionCaptor.getValue().getPayableAmount()).isEqualByComparingTo("90000.00");

            // then — audit hệ thống
            verify(auditService).recordSystem(eq("COUPON_REDEEMED"), eq("COUPON"), isNull(),
                    contains("code=" + coupon.getCode()));

            // then — security signal: mỗi lần redeem được ghi nhận để phát hiện lạm dụng
            ArgumentCaptor<SecuritySignal> signalCaptor = ArgumentCaptor.forClass(SecuritySignal.class);
            verify(securitySignalService).record(signalCaptor.capture());
            SecuritySignal signal = signalCaptor.getValue();
            assertThat(signal.type()).isEqualTo(SecurityEventType.COUPON_ABUSE);
            assertThat(signal.severity()).isEqualTo(SecuritySeverity.LOW);
            assertThat(signal.userId()).isEqualTo(USER_ID);
            assertThat(signal.ip()).isEqualTo(CLIENT_IP);
            assertThat(signal.riskPoints()).isEqualTo(10.0);
            assertThat(signal.metadata()).contains("couponCode=" + coupon.getCode());
        }

        @Test
        @DisplayName("signal pipeline lỗi (RuntimeException) → vẫn redeem thành công")
        void stillRecordsRedemption_whenSecuritySignalFails() {
            // given
            Coupon coupon = CouponBuilder.aCoupon().withUniqueCode("TEST").build();
            UserAccount user = aUser();
            OrderRecord order = anOrder(user);
            given(couponRedemptionRepository.existsByOrder_Id(any())).willReturn(false);
            given(couponRepository.atomicIncrementUsage(any())).willReturn(1);
            given(clientIpResolver.resolveCurrent()).willReturn(CLIENT_IP);
            doThrow(new IllegalStateException("signal pipeline down"))
                    .when(securitySignalService).record(any());

            // when — không ném exception
            couponService.redeemForOrder(user, order, anAppliedCoupon(coupon, true));

            // then — redemption + audit vẫn được ghi
            verify(couponRedemptionRepository).save(any());
            verify(auditService).recordSystem(eq("COUPON_REDEEMED"), eq("COUPON"), isNull(), anyString());
        }

        @Test
        @DisplayName("thua race atomic update (updated=0) → nhả slot Redis + 409 'Coupon usage limit reached'")
        void releasesRedisClaim_whenAtomicUpdateLosesRace() {
            // given
            Coupon coupon = CouponBuilder.aCoupon().withUniqueCode("TEST")
                    .withUsageLimit(2).withPerUserLimit(1).build();
            UserAccount user = aUser();
            OrderRecord order = anOrder(user);
            given(couponRedemptionRepository.existsByOrder_Id(any())).willReturn(false);
            given(couponRepository.atomicIncrementUsage(any())).willReturn(0);

            // when/then
            assertThatThrownBy(() -> couponService.redeemForOrder(user, order, anAppliedCoupon(coupon, true)))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
                    .hasMessageContaining("Coupon usage limit reached");

            verify(couponRedisService).release(coupon.getCode(), USER_ID, 2, 1);
            verify(couponRedemptionRepository, never()).save(any());
            verifyNoInteractions(auditService, securitySignalService);
        }

        @Test
        @DisplayName("coupon hết hạn giữa chừng → re-validate tại redeem chặn lại, không cộng lượt")
        void revalidatesCoupon_atRedeemTime() {
            // given
            Coupon coupon = CouponBuilder.aCoupon().withUniqueCode("TEST").expired().build();
            OrderRecord order = anOrder(aUser());

            // when/then
            assertThatThrownBy(() -> couponService.redeemForOrder(aUser(), order, anAppliedCoupon(coupon, true)))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
                    .hasMessageContaining("Coupon has expired");

            verify(couponRepository, never()).atomicIncrementUsage(any());
            verifyNoInteractions(auditService, securitySignalService);
        }
    }

    @Nested
    @DisplayName(" khi ROLLBACK slot Redis ")
    class RollbackPreClaim {

        @Test
        @DisplayName("đã giữ slot Redis thành công → rollback nhả slot cho đúng coupon/user")
        void releasesRedisClaim_whenAcquired() {
            // given
            Coupon coupon = CouponBuilder.aCoupon().withUniqueCode("TEST")
                    .withUsageLimit(2).withPerUserLimit(1).build();
            AppliedCoupon applied = new AppliedCoupon(coupon, new BigDecimal("100000.00"),
                    new BigDecimal("10000.00"), new BigDecimal("90000.00"), true);

            // when
            couponService.rollbackPreClaim(USER_ID, applied);

            // then
            verify(couponRedisService).release(coupon.getCode(), USER_ID, 2, 1);
        }

        @Test
        @DisplayName("không giữ slot Redis (hoặc applied null) → không đụng Redis")
        void doesNothing_whenNotAcquiredFromRedis() {
            // given
            Coupon coupon = CouponBuilder.aCoupon().withUniqueCode("TEST").build();
            AppliedCoupon notAcquired = new AppliedCoupon(coupon, new BigDecimal("100000.00"),
                    BigDecimal.ZERO, new BigDecimal("100000.00"), false);

            // when
            couponService.rollbackPreClaim(USER_ID, notAcquired);
            couponService.rollbackPreClaim(USER_ID, null);

            // then
            verifyNoInteractions(couponRedisService);
        }
    }
}
