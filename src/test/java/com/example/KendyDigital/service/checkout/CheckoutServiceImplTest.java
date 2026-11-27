package com.example.KendyDigital.service.checkout;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.MessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import com.example.KendyDigital.common.CodeGenerator;
import com.example.KendyDigital.dto.checkout.request.CreateServiceCheckoutRequest;
import com.example.KendyDigital.dto.checkout.response.CheckoutResponse;
import com.example.KendyDigital.dto.coupon.AppliedCoupon;
import com.example.KendyDigital.dto.order.request.CreateOrderRequest;
import com.example.KendyDigital.model.admin.AdminNotification;
import com.example.KendyDigital.model.catalog.ServiceCtaType;
import com.example.KendyDigital.model.catalog.ServiceItem;
import com.example.KendyDigital.model.catalog.ServiceStatus;
import com.example.KendyDigital.model.catalog.ServiceStockStatus;
import com.example.KendyDigital.model.catalog.ServiceType;
import com.example.KendyDigital.model.checkout.CheckoutSession;
import com.example.KendyDigital.model.checkout.CheckoutStatus;
import com.example.KendyDigital.model.coupon.Coupon;
import com.example.KendyDigital.model.deposit.DepositRequest;
import com.example.KendyDigital.model.deposit.DepositStatus;
import com.example.KendyDigital.model.order.OrderRecord;
import com.example.KendyDigital.model.user.UserAccount;
import com.example.KendyDigital.model.user.UserRole;
import com.example.KendyDigital.model.user.UserStatus;
import com.example.KendyDigital.repository.AdminNotificationRepository;
import com.example.KendyDigital.repository.CheckoutSessionRepository;
import com.example.KendyDigital.repository.DepositRequestRepository;
import com.example.KendyDigital.repository.OrderRepository;
import com.example.KendyDigital.repository.ServiceItemRepository;
import com.example.KendyDigital.repository.UserAccountRepository;
import com.example.KendyDigital.service.audit.AuditService;
import com.example.KendyDigital.service.checkout.impl.CheckoutServiceImpl;
import com.example.KendyDigital.service.deposit.DepositService;
import com.example.KendyDigital.service.notification.EmailNotificationService;
import com.example.KendyDigital.service.notification.UserNotificationService;
import com.example.KendyDigital.service.order.OrderService;
import com.example.KendyDigital.service.product_inventory.AccountInventoryService;
import com.example.KendyDigital.service.product_inventory.CouponService;
import com.example.KendyDigital.testsupport.builder.CouponBuilder;
import com.example.KendyDigital.testsupport.builder.DepositRequestBuilder;
import com.example.KendyDigital.testsupport.builder.UserAccountBuilder;

/**
 * Unit test service mua hàng trung tâm {@link CheckoutServiceImpl} — mock đủ 15 dependency,
 * cô lập hoàn toàn khỏi DB/Redis/bên ngoài.
 *
 * <p>Lưu ý thiết kế: {@code WalletLedgerService} KHÔNG phải dependency của CheckoutServiceImpl.
 * Luồng "đủ tiền" của checkout là: deposit đã COMPLETED (webhook/DepositService ghi có ví)
 * → completePaidDeposit tạo order ngay (status ORDER_CREATED); luồng "chưa có tiền" là
 * createServiceCheckout luôn tạo deposit chuyển khoản + session PENDING_PAYMENT.</p>
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("CheckoutServiceImpl — luồng mua service trung tâm (15 dependency)")
class CheckoutServiceImplTest {

    private static final Long USER_ID = 42L;
    private static final Long SERVICE_ID = 12L;
    private static final Long DEPOSIT_ID = 7L;
    private static final Long CHECKOUT_ID = 55L;
    private static final Long ORDER_ID = 99L;
    private static final BigDecimal PRICE = new BigDecimal("100000.00");
    private static final String IDEMPOTENCY_KEY = "KEY-42";
    private static final String INPUT_DATA = "{\"note\":\"goi cuoc\"}";

    private static final AtomicLong SEQ = new AtomicLong(System.currentTimeMillis() % 1_000_000);

    @Mock
    private CheckoutSessionRepository checkoutSessionRepository;
    @Mock
    private DepositRequestRepository depositRequestRepository;
    @Mock
    private OrderRepository orderRepository;
    @Mock
    private ServiceItemRepository serviceItemRepository;
    @Mock
    private UserAccountRepository userAccountRepository;
    @Mock
    private DepositService depositService;
    @Mock
    private OrderService orderService;
    @Mock
    private CodeGenerator codeGenerator;
    @Mock
    private AuditService auditService;
    @Mock
    private AccountInventoryService accountInventoryService;
    @Mock
    private UserNotificationService userNotificationService;
    @Mock
    private AdminNotificationRepository adminNotificationRepository;
    @Mock
    private CouponService couponService;
    @Mock
    private EmailNotificationService emailNotificationService;
    @Mock
    private MessageSource messageSource;

    @InjectMocks
    private CheckoutServiceImpl checkoutService;

    private UserAccount user;

    @BeforeEach
    void setUp() {
        user = UserAccountBuilder.aUser().withId(USER_ID).withBalance(0).build();
    }

    // ---------------------------------------------------------------------
    // Helpers — mỗi test tự stub đúng những gì nó đi qua (thân thiện strict stubs)
    // ---------------------------------------------------------------------

    private void givenActiveUser() {
        given(userAccountRepository.findByIdForUpdate(USER_ID)).willReturn(Optional.of(user));
    }

    private ServiceItem aService(ServiceType type) {
        return aService(type, PRICE);
    }

    private ServiceItem aService(ServiceType type, BigDecimal price) {
        ServiceItem service = new ServiceItem("Netflix Premium", "netflix-" + UUID.randomUUID(),
                "Gói Netflix 1 tháng", "Gói dùng chung 4K", price, type, ServiceStatus.ACTIVE);
        service.setId(SERVICE_ID);
        return service;
    }

    private DepositRequest aDeposit(BigDecimal amount) {
        return DepositRequestBuilder.aDeposit(user).withId(DEPOSIT_ID).withAmount(amount).build();
    }

    private AppliedCoupon noCoupon(BigDecimal original, BigDecimal payable) {
        return new AppliedCoupon(null, original, new BigDecimal("0.00"), payable);
    }

    private AppliedCoupon couponDeal(BigDecimal discount, BigDecimal payable) {
        Coupon coupon = CouponBuilder.aCoupon().withUniqueCode("SALE").build();
        return new AppliedCoupon(coupon, PRICE, discount, payable);
    }

    private CheckoutSession aSession(ServiceItem service, DepositRequest deposit, String idempotencyKey) {
        CheckoutSession session = new CheckoutSession("CHK" + SEQ.incrementAndGet(), user, service, deposit,
                INPUT_DATA, idempotencyKey);
        ReflectionTestUtils.setField(session, "id", CHECKOUT_ID);
        return session;
    }

    private OrderRecord anOrder(ServiceItem service, String idempotencyKey) {
        OrderRecord order = new OrderRecord("ORD" + SEQ.incrementAndGet(), user, service, PRICE,
                INPUT_DATA, idempotencyKey);
        ReflectionTestUtils.setField(order, "id", ORDER_ID);
        return order;
    }

    private void stubSaveAssigningId() {
        given(checkoutSessionRepository.save(any(CheckoutSession.class))).willAnswer(invocation -> {
            CheckoutSession session = invocation.getArgument(0);
            ReflectionTestUtils.setField(session, "id", CHECKOUT_ID);
            return session;
        });
    }

    private void stubCheckoutCodes(String... checkoutCodes) {
        if (checkoutCodes.length == 1) {
            given(codeGenerator.generate("CHK", 10)).willReturn(checkoutCodes[0]);
        } else {
            given(codeGenerator.generate("CHK", 10))
                    .willReturn(checkoutCodes[0], Arrays.copyOfRange(checkoutCodes, 1, checkoutCodes.length));
        }
        for (String code : checkoutCodes) {
            given(checkoutSessionRepository.existsByCheckoutCode(code)).willReturn(false);
        }
    }

    /** Stub trọn vẹn happy-path tạo checkout và gọi service. */
    private CheckoutResponse checkoutSuccessfully(ServiceItem service, String idempotencyKey, String couponCode,
            BigDecimal expectedOriginal, AppliedCoupon applied, String... checkoutCodes) {
        given(serviceItemRepository.findByPublicId(service.getPublicId())).willReturn(Optional.of(service));
        given(couponService.applyForPurchase(user, service, expectedOriginal, couponCode)).willReturn(applied);
        given(depositService.createDepositForAmount(USER_ID, applied.payableAmount()))
                .willReturn(aDeposit(applied.payableAmount()));
        stubCheckoutCodes(checkoutCodes);
        stubSaveAssigningId();
        return checkoutService.createServiceCheckout(USER_ID,
                new CreateServiceCheckoutRequest(service.getPublicId(), INPUT_DATA, idempotencyKey, couponCode));
    }

    // ---------------------------------------------------------------------
    // 1. Idempotency
    // ---------------------------------------------------------------------
    @Nested
    @DisplayName(" khi idempotencyKey đã tồn tại ")
    class IdempotencyKey {

        @Test
        @DisplayName("key đã tồn tại → trả session cũ, KHÔNG tạo deposit/order/session mới")
        void returnsExistingSession_withoutCreatingAnything() {
            // given
            ServiceItem service = aService(ServiceType.MANUAL);
            DepositRequest deposit = aDeposit(PRICE);
            CheckoutSession existing = new CheckoutSession("CHKEXIST001", user, service, deposit, INPUT_DATA,
                    IDEMPOTENCY_KEY);
            existing.applyPricing(PRICE, new BigDecimal("0.00"), null);
            given(checkoutSessionRepository.findByUser_IdAndIdempotencyKey(USER_ID, IDEMPOTENCY_KEY))
                    .willReturn(Optional.of(existing));

            // when
            CheckoutResponse response = checkoutService.createServiceCheckout(USER_ID,
                    new CreateServiceCheckoutRequest(service.getPublicId(), INPUT_DATA, IDEMPOTENCY_KEY, null));

            // then — đúng session cũ
            assertThat(response.checkoutCode()).isEqualTo("CHKEXIST001");
            assertThat(response.status()).isEqualTo(CheckoutStatus.PENDING_PAYMENT);

            // then — không ghi gì thêm
            verify(checkoutSessionRepository, never()).save(any());
            verify(userAccountRepository, never()).findByIdForUpdate(any());
            verify(serviceItemRepository, never()).findByPublicId(any());
            verify(couponService, never()).applyForPurchase(any(), any(), any(), any());
            verify(depositService, never()).createDepositForAmount(any(), any());
            verify(orderRepository, never()).findByUser_IdAndIdempotencyKey(any(), any());
        }

        @Test
        @DisplayName("key chỉ toàn khoảng trắng → coi như không có key, vẫn tạo mới bình thường")
        void treatsBlankKeyAsAbsent_andCreatesNormally() {
            // given
            ServiceItem service = aService(ServiceType.MANUAL);
            givenActiveUser();

            // when
            CheckoutResponse response = checkoutSuccessfully(service, "   ", null, PRICE,
                    noCoupon(PRICE, PRICE), "CHK" + SEQ.incrementAndGet());

            // then
            assertThat(response.status()).isEqualTo(CheckoutStatus.PENDING_PAYMENT);
            verify(checkoutSessionRepository, never()).findByUser_IdAndIdempotencyKey(any(), any());
        }

        @Test
        @DisplayName("key có khoảng trắng thừa → được trim trước khi tra cứu")
        void trimsIdempotencyKey_beforeLookup() {
            // given
            ServiceItem service = aService(ServiceType.MANUAL);
            givenActiveUser();

            // when
            checkoutSuccessfully(service, "  KEY-TRIM  ", null, PRICE, noCoupon(PRICE, PRICE),
                    "CHK" + SEQ.incrementAndGet());

            // then — tra cứu đúng 2 lần (trước và sau khi lock user) bằng key đã trim
            verify(checkoutSessionRepository, times(2))
                    .findByUser_IdAndIdempotencyKey(USER_ID, "KEY-TRIM");
        }

        @Test
        @DisplayName("key xuất hiện giữa lúc chờ lock (race) → trả session cũ sau khi đã lock user")
        void returnsExistingSession_whenKeyAppearsWhileWaitingForLock() {
            // given — lần tra cứu đầu rỗng, lần thứ hai (sau lock) thấy session
            ServiceItem service = aService(ServiceType.MANUAL);
            DepositRequest deposit = aDeposit(PRICE);
            CheckoutSession existing = new CheckoutSession("CHKRACE001", user, service, deposit, INPUT_DATA,
                    IDEMPOTENCY_KEY);
            givenActiveUser();
            given(checkoutSessionRepository.findByUser_IdAndIdempotencyKey(USER_ID, IDEMPOTENCY_KEY))
                    .willReturn(Optional.empty(), Optional.of(existing));

            // when
            CheckoutResponse response = checkoutService.createServiceCheckout(USER_ID,
                    new CreateServiceCheckoutRequest(service.getPublicId(), INPUT_DATA, IDEMPOTENCY_KEY, null));

            // then
            assertThat(response.checkoutCode()).isEqualTo("CHKRACE001");
            verify(userAccountRepository).findByIdForUpdate(USER_ID);
            verify(checkoutSessionRepository, never()).save(any());
            verify(depositService, never()).createDepositForAmount(any(), any());
            verify(couponService, never()).applyForPurchase(any(), any(), any(), any());
        }
    }

    // ---------------------------------------------------------------------
    // 2. Trạng thái user + khoá bi quan
    // ---------------------------------------------------------------------
    @Nested
    @DisplayName(" khi kiểm tra user ")
    class UserGuard {

        @Test
        @DisplayName("user không tồn tại → 404, không tạo gì")
        void throws404_whenUserNotFound() {
            // given
            given(userAccountRepository.findByIdForUpdate(USER_ID)).willReturn(Optional.empty());

            // when/then
            assertThatThrownBy(() -> checkoutService.createServiceCheckout(USER_ID,
                    new CreateServiceCheckoutRequest(UUID.randomUUID(), INPUT_DATA, null, null)))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND))
                    .hasMessageContaining("User not found");

            verify(checkoutSessionRepository, never()).save(any());
            verify(depositService, never()).createDepositForAmount(any(), any());
            verify(couponService, never()).applyForPurchase(any(), any(), any(), any());
        }

        @ParameterizedTest(name = "[{index}] status = {0} → 403")
        @EnumSource(value = UserStatus.class, names = {"LOCKED", "PENDING_VERIFY", "DELETED"})
        @DisplayName("user không ACTIVE → 403, sau khi đã lock user bằng findByIdForUpdate")
        void throws403_whenUserNotActive(UserStatus status) {
            // given
            user.setStatus(status);
            givenActiveUser();

            // when/then
            assertThatThrownBy(() -> checkoutService.createServiceCheckout(USER_ID,
                    new CreateServiceCheckoutRequest(UUID.randomUUID(), INPUT_DATA, null, null)))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN))
                    .hasMessageContaining("User is not active");

            // lock bi quan luôn được gọi trước khi kiểm tra trạng thái
            verify(userAccountRepository).findByIdForUpdate(USER_ID);
            verify(checkoutSessionRepository, never()).save(any());
            verify(depositService, never()).createDepositForAmount(any(), any());
        }
    }

    // ---------------------------------------------------------------------
    // 3. Kiểm tra service trước khi mua
    // ---------------------------------------------------------------------
    @Nested
    @DisplayName(" khi kiểm tra service trước khi mua ")
    class ServiceValidation {

        @Test
        @DisplayName("service không tồn tại theo publicId → 404")
        void throws404_whenServiceNotFound() {
            // given
            givenActiveUser();
            UUID missingId = UUID.randomUUID();
            given(serviceItemRepository.findByPublicId(missingId)).willReturn(Optional.empty());

            // when/then
            assertThatThrownBy(() -> checkoutService.createServiceCheckout(USER_ID,
                    new CreateServiceCheckoutRequest(missingId, INPUT_DATA, null, null)))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND))
                    .hasMessageContaining("Service not found");

            verify(couponService, never()).applyForPurchase(any(), any(), any(), any());
        }

        @ParameterizedTest(name = "[{index}] status = {0} → 403")
        @EnumSource(value = ServiceStatus.class, names = {"DRAFT", "INACTIVE", "MAINTENANCE"})
        @DisplayName("service không ACTIVE → 403")
        void throws403_whenServiceNotActive(ServiceStatus status) {
            // given
            ServiceItem service = aService(ServiceType.MANUAL);
            service.changeStatus(status);
            givenActiveUser();
            given(serviceItemRepository.findByPublicId(service.getPublicId())).willReturn(Optional.of(service));

            // when/then
            assertThatThrownBy(() -> checkoutService.createServiceCheckout(USER_ID,
                    new CreateServiceCheckoutRequest(service.getPublicId(), INPUT_DATA, null, null)))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN))
                    .hasMessageContaining("Service is not active");

            verify(couponService, never()).applyForPurchase(any(), any(), any(), any());
        }

        @Test
        @DisplayName("service hết hàng (OUT_OF_STOCK) → 409")
        void throws409_whenServiceOutOfStock() {
            // given
            ServiceItem service = aService(ServiceType.MANUAL);
            service.setStockStatus(ServiceStockStatus.OUT_OF_STOCK);
            givenActiveUser();
            given(serviceItemRepository.findByPublicId(service.getPublicId())).willReturn(Optional.of(service));

            // when/then
            assertThatThrownBy(() -> checkoutService.createServiceCheckout(USER_ID,
                    new CreateServiceCheckoutRequest(service.getPublicId(), INPUT_DATA, null, null)))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
                    .hasMessageContaining("out of stock");
        }

        @Test
        @DisplayName("service chỉ tư vấn (CONSULTING_ONLY) → 409")
        void throws409_whenServiceConsultingOnly() {
            // given
            ServiceItem service = aService(ServiceType.MANUAL);
            service.setStockStatus(ServiceStockStatus.CONSULTING_ONLY);
            givenActiveUser();
            given(serviceItemRepository.findByPublicId(service.getPublicId())).willReturn(Optional.of(service));

            // when/then
            assertThatThrownBy(() -> checkoutService.createServiceCheckout(USER_ID,
                    new CreateServiceCheckoutRequest(service.getPublicId(), INPUT_DATA, null, null)))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
                    .hasMessageContaining("consultation");
        }

        @ParameterizedTest(name = "[{index}] ctaType = {0} → 409")
        @EnumSource(value = ServiceCtaType.class, names = {"CONTACT", "CONSULT"})
        @DisplayName("CTA không phải BUY_NOW → 409 (cần tư vấn trước khi mua)")
        void throws409_whenCtaIsNotBuyNow(ServiceCtaType ctaType) {
            // given
            ServiceItem service = aService(ServiceType.MANUAL);
            service.setCtaType(ctaType);
            givenActiveUser();
            given(serviceItemRepository.findByPublicId(service.getPublicId())).willReturn(Optional.of(service));

            // when/then
            assertThatThrownBy(() -> checkoutService.createServiceCheckout(USER_ID,
                    new CreateServiceCheckoutRequest(service.getPublicId(), INPUT_DATA, null, null)))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
                    .hasMessageContaining("consultation");
        }

        @Test
        @DisplayName("ACCOUNT_STOCK hết credential (availableCount = 0) → 409 + đánh dấu service OUT_OF_STOCK")
        void throws409_whenAccountStockHasNoCredential_andMarksServiceOutOfStock() {
            // given
            ServiceItem service = aService(ServiceType.ACCOUNT_STOCK);
            givenActiveUser();
            given(serviceItemRepository.findByPublicId(service.getPublicId())).willReturn(Optional.of(service));
            given(accountInventoryService.availableCount(SERVICE_ID)).willReturn(0L);

            // when/then
            assertThatThrownBy(() -> checkoutService.createServiceCheckout(USER_ID,
                    new CreateServiceCheckoutRequest(service.getPublicId(), INPUT_DATA, null, null)))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
                    .hasMessageContaining("No account credentials");

            // dọn reservation hết hạn đã chạy, service bị gắn cờ hết hàng
            verify(accountInventoryService).releaseExpiredReservations(any(Instant.class));
            assertThat(service.getStockStatus()).isEqualTo(ServiceStockStatus.OUT_OF_STOCK);
            verify(couponService, never()).applyForPurchase(any(), any(), any(), any());
        }

        @ParameterizedTest(name = "[{index}] price = {0} → 400")
        @ValueSource(strings = {"0", "-0.01"})
        @NullSource
        @DisplayName("giá service ≤ 0 hoặc null → 400")
        void throws400_whenPriceIsNotPositive(BigDecimal price) {
            // given
            ServiceItem service = aService(ServiceType.MANUAL, price);
            givenActiveUser();
            given(serviceItemRepository.findByPublicId(service.getPublicId())).willReturn(Optional.of(service));

            // when/then
            assertThatThrownBy(() -> checkoutService.createServiceCheckout(USER_ID,
                    new CreateServiceCheckoutRequest(service.getPublicId(), INPUT_DATA, null, null)))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST))
                    .hasMessageContaining("price must be greater than zero");

            verify(couponService, never()).applyForPurchase(any(), any(), any(), any());
        }
    }

    // ---------------------------------------------------------------------
    // 4. Áp coupon + định giá
    // ---------------------------------------------------------------------
    @Nested
    @DisplayName(" khi áp coupon ")
    class CouponPricing {

        @Test
        @DisplayName("thiếu tiền (chuyển khoản) → tạo deposit + session PENDING_PAYMENT; có coupon → giá đúng")
        void createsDepositAndPendingSession_withCorrectPricing_whenCouponApplied() {
            // given
            ServiceItem service = aService(ServiceType.MANUAL);
            givenActiveUser();
            AppliedCoupon applied = couponDeal(new BigDecimal("10000.00"), new BigDecimal("90000.00"));

            // when — giảm 10.000 trên giá 100.000, còn phải chuyển khoản 90.000
            CheckoutResponse response = checkoutSuccessfully(service, IDEMPOTENCY_KEY, "SALE10", PRICE,
                    applied, "CHK" + SEQ.incrementAndGet());

            // then — session lưu đúng 3 giá trị định giá
            ArgumentCaptor<CheckoutSession> sessionCaptor = ArgumentCaptor.forClass(CheckoutSession.class);
            verify(checkoutSessionRepository).save(sessionCaptor.capture());
            CheckoutSession saved = sessionCaptor.getValue();
            assertThat(saved.getOriginalAmount()).isEqualByComparingTo("100000");
            assertThat(saved.getDiscountAmount()).isEqualByComparingTo("10000");
            assertThat(saved.getCouponCode()).isEqualTo(applied.code());
            assertThat(saved.getStatus()).isEqualTo(CheckoutStatus.PENDING_PAYMENT);

            // then — response phóng chiếu đúng
            assertThat(response.serviceId()).isEqualTo(service.getPublicId());
            assertThat(response.serviceName()).isEqualTo("Netflix Premium");
            assertThat(response.originalAmount()).isEqualByComparingTo("100000");
            assertThat(response.discountAmount()).isEqualByComparingTo("10000");
            assertThat(response.couponCode()).isEqualTo(applied.code());
            assertThat(response.amount()).isEqualByComparingTo("90000");
            assertThat(response.status()).isEqualTo(CheckoutStatus.PENDING_PAYMENT);
            assertThat(response.checkoutCode()).startsWith("CHK");

            // then — deposit tạo đúng số tiền phải trả sau giảm giá
            ArgumentCaptor<BigDecimal> depositAmount = ArgumentCaptor.forClass(BigDecimal.class);
            verify(depositService).createDepositForAmount(eq(USER_ID), depositAmount.capture());
            assertThat(depositAmount.getValue()).isEqualByComparingTo("90000");

            // then — khoá bi quan user + audit
            verify(userAccountRepository).findByIdForUpdate(USER_ID);
            verify(auditService).recordSystem(eq("CHECKOUT_CREATED"), eq("CHECKOUT_SESSION"), eq(CHECKOUT_ID),
                    eq("depositId=7,serviceId=12"));
        }

        @Test
        @DisplayName("giá service được làm tròn scale 2 (HALF_UP) trước khi áp coupon")
        void roundsPriceToTwoDecimals_beforeApplyingCoupon() {
            // given — 150000.505 làm tròn lên 150000.51
            ServiceItem service = aService(ServiceType.MANUAL, new BigDecimal("150000.505"));
            givenActiveUser();
            AppliedCoupon applied = noCoupon(new BigDecimal("150000.51"), new BigDecimal("150000.51"));

            // when
            checkoutSuccessfully(service, null, null, new BigDecimal("150000.51"), applied,
                    "CHK" + SEQ.incrementAndGet());

            // then
            ArgumentCaptor<BigDecimal> priceCaptor = ArgumentCaptor.forClass(BigDecimal.class);
            verify(couponService).applyForPurchase(eq(user), eq(service), priceCaptor.capture(), isNull());
            assertThat(priceCaptor.getValue()).isEqualByComparingTo("150000.51").hasScaleOf(2);
        }

        @ParameterizedTest(name = "[{index}] payable = {0} → 400")
        @ValueSource(strings = {"1000", "999.99", "0"})
        @DisplayName("số tiền phải trả ≤ 1.000 VND sau coupon → 400 + rollback pre-claim coupon")
        void throws400_andRollsBackCoupon_whenPayableAmountTooSmall(String payable) {
            // given
            ServiceItem service = aService(ServiceType.MANUAL);
            givenActiveUser();
            given(serviceItemRepository.findByPublicId(service.getPublicId())).willReturn(Optional.of(service));
            AppliedCoupon applied = couponDeal(new BigDecimal("99000.00"), new BigDecimal(payable));
            given(couponService.applyForPurchase(user, service, PRICE, "SALE10")).willReturn(applied);

            // when/then
            assertThatThrownBy(() -> checkoutService.createServiceCheckout(USER_ID,
                    new CreateServiceCheckoutRequest(service.getPublicId(), INPUT_DATA, null, "SALE10")))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST))
                    .hasMessageContaining("1,000 VND");

            // bù trừ coupon đã giữ chỗ, không tạo deposit/session
            verify(couponService).rollbackPreClaim(eq(USER_ID), same(applied));
            verify(depositService, never()).createDepositForAmount(any(), any());
            verify(checkoutSessionRepository, never()).save(any());
        }

        @Test
        @DisplayName("boundary 1000.01 VND (ngay trên ngưỡng) → vẫn tạo checkout thành công")
        void acceptsCheckout_whenPayableJustAboveThreshold() {
            // given
            ServiceItem service = aService(ServiceType.MANUAL, new BigDecimal("1000.01"));
            givenActiveUser();
            AppliedCoupon applied = noCoupon(new BigDecimal("1000.01"), new BigDecimal("1000.01"));

            // when
            CheckoutResponse response = checkoutSuccessfully(service, null, null,
                    new BigDecimal("1000.01"), applied, "CHK" + SEQ.incrementAndGet());

            // then — không coupon: giảm giá 0
            assertThat(response.status()).isEqualTo(CheckoutStatus.PENDING_PAYMENT);
            assertThat(response.amount()).isEqualByComparingTo("1000.01");
            assertThat(response.discountAmount()).isEqualByComparingTo("0");
            assertThat(response.couponCode()).isNull();
            verify(depositService).createDepositForAmount(USER_ID, new BigDecimal("1000.01"));
        }
    }

    // ---------------------------------------------------------------------
    // 5. ACCOUNT_STOCK — giữ credential theo checkout
    // ---------------------------------------------------------------------
    @Nested
    @DisplayName(" khi service là ACCOUNT_STOCK (reserve credential) ")
    class AccountStockReservation {

        @Test
        @DisplayName("còn credential → reserveForCheckout gọi đúng (service, session, user, hạn deposit)")
        void reservesCredential_forAccountStockService() {
            // given
            ServiceItem service = aService(ServiceType.ACCOUNT_STOCK);
            givenActiveUser();
            DepositRequest deposit = aDeposit(PRICE);
            given(serviceItemRepository.findByPublicId(service.getPublicId())).willReturn(Optional.of(service));
            given(accountInventoryService.availableCount(SERVICE_ID)).willReturn(5L);
            given(couponService.applyForPurchase(user, service, PRICE, null)).willReturn(noCoupon(PRICE, PRICE));
            given(depositService.createDepositForAmount(USER_ID, PRICE)).willReturn(deposit);
            stubCheckoutCodes("CHK" + SEQ.incrementAndGet());
            stubSaveAssigningId();

            // when
            CheckoutResponse response = checkoutService.createServiceCheckout(USER_ID,
                    new CreateServiceCheckoutRequest(service.getPublicId(), INPUT_DATA, null, null));

            // then
            assertThat(response.status()).isEqualTo(CheckoutStatus.PENDING_PAYMENT);
            verify(accountInventoryService).releaseExpiredReservations(any(Instant.class));
            verify(accountInventoryService).reserveForCheckout(eq(SERVICE_ID), any(CheckoutSession.class),
                    eq(user), eq(deposit.getExpiredAt()));
            verify(accountInventoryService, never()).releaseReservationForCheckout(any());
        }

        @Test
        @DisplayName("service MANUAL → không reserve và không quét reservation hết hạn")
        void doesNotReserve_forManualService() {
            // given
            ServiceItem service = aService(ServiceType.MANUAL);
            givenActiveUser();

            // when
            checkoutSuccessfully(service, null, null, PRICE, noCoupon(PRICE, PRICE),
                    "CHK" + SEQ.incrementAndGet());

            // then
            verify(accountInventoryService, never()).releaseExpiredReservations(any(Instant.class));
            verify(accountInventoryService, never()).reserveForCheckout(any(), any(), any(), any());
            verify(accountInventoryService, never()).availableCount(any());
        }

        @Test
        @DisplayName("reserve credential ném exception → ném lại + rollback pre-claim coupon")
        void rollsBackCoupon_whenReserveCredentialFails() {
            // given
            ServiceItem service = aService(ServiceType.ACCOUNT_STOCK);
            givenActiveUser();
            given(serviceItemRepository.findByPublicId(service.getPublicId())).willReturn(Optional.of(service));
            given(accountInventoryService.availableCount(SERVICE_ID)).willReturn(5L);
            AppliedCoupon applied = noCoupon(PRICE, PRICE);
            given(couponService.applyForPurchase(user, service, PRICE, null)).willReturn(applied);
            given(depositService.createDepositForAmount(USER_ID, PRICE)).willReturn(aDeposit(PRICE));
            stubCheckoutCodes("CHK" + SEQ.incrementAndGet());
            stubSaveAssigningId();
            RuntimeException boom = new RuntimeException("credential vừa bị lấy mất");
            given(accountInventoryService.reserveForCheckout(eq(SERVICE_ID), any(CheckoutSession.class),
                    eq(user), any(Instant.class))).willThrow(boom);

            // when/then
            assertThatThrownBy(() -> checkoutService.createServiceCheckout(USER_ID,
                    new CreateServiceCheckoutRequest(service.getPublicId(), INPUT_DATA, null, null)))
                    .isSameAs(boom);

            verify(couponService).rollbackPreClaim(eq(USER_ID), same(applied));
            verify(auditService, never()).recordSystem(any(), any(), any(), any());
        }
    }

    // ---------------------------------------------------------------------
    // 6. Sinh mã checkout
    // ---------------------------------------------------------------------
    @Nested
    @DisplayName(" khi sinh mã checkout ")
    class CheckoutCode {

        @Test
        @DisplayName("mã trùng → sinh lại mã khác (vòng lặp uniqueness)")
        void regeneratesCode_whenCodeAlreadyExists() {
            // given — mã đầu tiên trùng, mã thứ hai chưa
            ServiceItem service = aService(ServiceType.MANUAL);
            givenActiveUser();
            given(serviceItemRepository.findByPublicId(service.getPublicId())).willReturn(Optional.of(service));
            given(couponService.applyForPurchase(user, service, PRICE, null)).willReturn(noCoupon(PRICE, PRICE));
            given(depositService.createDepositForAmount(USER_ID, PRICE)).willReturn(aDeposit(PRICE));
            String duplicate = "CHKDUP" + SEQ.incrementAndGet();
            String unique = "CHKOK" + SEQ.incrementAndGet();
            given(codeGenerator.generate("CHK", 10)).willReturn(duplicate, unique);
            given(checkoutSessionRepository.existsByCheckoutCode(duplicate)).willReturn(true);
            given(checkoutSessionRepository.existsByCheckoutCode(unique)).willReturn(false);
            stubSaveAssigningId();

            // when
            CheckoutResponse response = checkoutService.createServiceCheckout(USER_ID,
                    new CreateServiceCheckoutRequest(service.getPublicId(), INPUT_DATA, null, null));

            // then
            ArgumentCaptor<CheckoutSession> captor = ArgumentCaptor.forClass(CheckoutSession.class);
            verify(checkoutSessionRepository).save(captor.capture());
            assertThat(captor.getValue().getCheckoutCode()).isEqualTo(unique);
            assertThat(response.checkoutCode()).isEqualTo(unique);
        }
    }

    // ---------------------------------------------------------------------
    // 7. getStatus — tra cứu trạng thái
    // ---------------------------------------------------------------------
    @Nested
    @DisplayName(" khi tra cứu trạng thái getStatus ")
    class GetStatus {

        @Test
        @DisplayName("mã checkout không tồn tại → 404")
        void throws404_whenCheckoutCodeNotFound() {
            // given
            given(checkoutSessionRepository.findByCheckoutCodeForUpdate("KHONG-TON-TAI"))
                    .willReturn(Optional.empty());

            // when/then
            assertThatThrownBy(() -> checkoutService.getStatus(USER_ID, "KHONG-TON-TAI"))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND))
                    .hasMessageContaining("Checkout not found");
        }

        @Test
        @DisplayName("checkout của user khác → 404 (che giấu, không lộ IDOR)")
        void throws404_whenCheckoutBelongsToOtherUser() {
            // given
            UserAccount otherUser = UserAccountBuilder.aUser().withId(999L).build();
            ServiceItem service = aService(ServiceType.MANUAL);
            CheckoutSession session = new CheckoutSession("CHKOTHER01", otherUser, service, aDeposit(PRICE),
                    INPUT_DATA, null);
            ReflectionTestUtils.setField(session, "id", CHECKOUT_ID);
            given(checkoutSessionRepository.findByCheckoutCodeForUpdate("CHKOTHER01"))
                    .willReturn(Optional.of(session));

            // when/then — user 42 hỏi checkout của user 999
            assertThatThrownBy(() -> checkoutService.getStatus(USER_ID, "CHKOTHER01"))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND))
                    .hasMessageContaining("Checkout not found");

            verify(depositRequestRepository, never()).findByDepositCodeForUpdate(any());
            verify(orderService, never()).createForCheckout(any(), any(), any());
        }

        @Test
        @DisplayName("đã có order gắn với session → trả ORDER_CREATED, không đụng tới deposit")
        void returnsOrderCreated_withoutTouchingDeposit_whenOrderAlreadyAttached() {
            // given
            ServiceItem service = aService(ServiceType.MANUAL);
            CheckoutSession session = aSession(service, aDeposit(PRICE), IDEMPOTENCY_KEY);
            OrderRecord order = anOrder(service, IDEMPOTENCY_KEY);
            session.attachOrder(order);
            given(checkoutSessionRepository.findByCheckoutCodeForUpdate(session.getCheckoutCode()))
                    .willReturn(Optional.of(session));

            // when
            CheckoutResponse response = checkoutService.getStatus(USER_ID, session.getCheckoutCode());

            // then
            assertThat(response.status()).isEqualTo(CheckoutStatus.ORDER_CREATED);
            assertThat(response.order()).isNotNull();
            assertThat(response.order().orderCode()).isEqualTo(order.getOrderCode());
            verify(depositRequestRepository, never()).findByDepositCodeForUpdate(any());
            verify(orderService, never()).createForCheckout(any(), any(), any());
        }
    }

    // ---------------------------------------------------------------------
    // 8. completePaidDeposit — tiền đã về (đủ tiền) → tạo order ngay
    // ---------------------------------------------------------------------
    @Nested
    @DisplayName(" khi deposit được thanh toán (completePaidDeposit) ")
    class CompletePaidDeposit {

        @Test
        @DisplayName("không có session nào gắn với depositId → trả null, không làm gì")
        void returnsNull_whenNoSessionForDeposit() {
            // given
            given(checkoutSessionRepository.findByDepositRequestIdForUpdate(DEPOSIT_ID))
                    .willReturn(Optional.empty());

            // when
            CheckoutResponse response = checkoutService.completePaidDeposit(DEPOSIT_ID);

            // then
            assertThat(response).isNull();
            verify(depositRequestRepository, never()).findByDepositCodeForUpdate(any());
            verify(orderService, never()).createForCheckout(any(), any(), any());
        }

        @Test
        @DisplayName("deposit bị huỷ → session CANCELLED + nhả reservation, không tạo order")
        void marksCancelled_whenDepositCancelled() {
            // given
            ServiceItem service = aService(ServiceType.MANUAL);
            DepositRequest deposit = DepositRequestBuilder.aDeposit(user).withId(DEPOSIT_ID)
                    .withAmount(PRICE).withStatus(DepositStatus.CANCELLED).build();
            CheckoutSession session = aSession(service, deposit, IDEMPOTENCY_KEY);
            given(checkoutSessionRepository.findByDepositRequestIdForUpdate(DEPOSIT_ID))
                    .willReturn(Optional.of(session));
            given(depositRequestRepository.findByDepositCodeForUpdate(deposit.getDepositCode()))
                    .willReturn(Optional.of(deposit));

            // when
            CheckoutResponse response = checkoutService.completePaidDeposit(DEPOSIT_ID);

            // then
            assertThat(response.status()).isEqualTo(CheckoutStatus.CANCELLED);
            verify(accountInventoryService).releaseReservationForCheckout(CHECKOUT_ID);
            verify(accountInventoryService, never()).hasUsableReservation(any(), any(), any(), any());
            verify(orderService, never()).createForCheckout(any(), any(), any());
        }

        @Test
        @DisplayName("deposit ở trạng thái EXPIRED → session EXPIRED + nhả reservation")
        void marksExpired_whenDepositStatusExpired() {
            // given
            ServiceItem service = aService(ServiceType.MANUAL);
            DepositRequest deposit = DepositRequestBuilder.aDeposit(user).withId(DEPOSIT_ID)
                    .withAmount(PRICE).withStatus(DepositStatus.EXPIRED).build();
            CheckoutSession session = aSession(service, deposit, IDEMPOTENCY_KEY);
            given(checkoutSessionRepository.findByDepositRequestIdForUpdate(DEPOSIT_ID))
                    .willReturn(Optional.of(session));
            given(depositRequestRepository.findByDepositCodeForUpdate(deposit.getDepositCode()))
                    .willReturn(Optional.of(deposit));

            // when
            CheckoutResponse response = checkoutService.completePaidDeposit(DEPOSIT_ID);

            // then
            assertThat(response.status()).isEqualTo(CheckoutStatus.EXPIRED);
            verify(accountInventoryService).releaseReservationForCheckout(CHECKOUT_ID);
            verify(orderService, never()).createForCheckout(any(), any(), any());
        }

        @Test
        @DisplayName("deposit còn PENDING nhưng đã quá hạn (expiredAt trong quá khứ) → EXPIRED + nhả reservation")
        void marksExpired_whenDepositStillPendingButPastDeadline() {
            // given — trạng thái chưa kịp cập nhật EXPIRED nhưng thời gian đã quá
            ServiceItem service = aService(ServiceType.MANUAL);
            DepositRequest deposit = DepositRequestBuilder.aDeposit(user).withId(DEPOSIT_ID)
                    .withAmount(PRICE).expired().build();
            CheckoutSession session = aSession(service, deposit, IDEMPOTENCY_KEY);
            given(checkoutSessionRepository.findByDepositRequestIdForUpdate(DEPOSIT_ID))
                    .willReturn(Optional.of(session));
            given(depositRequestRepository.findByDepositCodeForUpdate(deposit.getDepositCode()))
                    .willReturn(Optional.of(deposit));

            // when
            CheckoutResponse response = checkoutService.completePaidDeposit(DEPOSIT_ID);

            // then
            assertThat(response.status()).isEqualTo(CheckoutStatus.EXPIRED);
            verify(accountInventoryService).releaseReservationForCheckout(CHECKOUT_ID);
            verify(orderService, never()).createForCheckout(any(), any(), any());
        }

        @Test
        @DisplayName("deposit PENDING còn hạn → session giữ PENDING_PAYMENT, không nhả reservation")
        void keepsPendingPayment_whenDepositStillPendingAndNotExpired() {
            // given
            ServiceItem service = aService(ServiceType.MANUAL);
            DepositRequest deposit = aDeposit(PRICE);
            CheckoutSession session = aSession(service, deposit, IDEMPOTENCY_KEY);
            given(checkoutSessionRepository.findByDepositRequestIdForUpdate(DEPOSIT_ID))
                    .willReturn(Optional.of(session));
            given(depositRequestRepository.findByDepositCodeForUpdate(deposit.getDepositCode()))
                    .willReturn(Optional.of(deposit));

            // when
            CheckoutResponse response = checkoutService.completePaidDeposit(DEPOSIT_ID);

            // then
            assertThat(response.status()).isEqualTo(CheckoutStatus.PENDING_PAYMENT);
            assertThat(session.getStatus()).isEqualTo(CheckoutStatus.PENDING_PAYMENT);
            verify(accountInventoryService, never()).releaseReservationForCheckout(any());
            verify(orderService, never()).createForCheckout(any(), any(), any());
            verify(auditService, never()).recordSystem(any(), any(), any(), any());
        }

        @Test
        @DisplayName("đủ tiền (deposit COMPLETED) → markPaid + tạo order ngay, status ORDER_CREATED + audit")
        void createsOrderImmediately_whenDepositCompleted() {
            // given
            ServiceItem service = aService(ServiceType.MANUAL);
            DepositRequest deposit = DepositRequestBuilder.aDeposit(user).withId(DEPOSIT_ID)
                    .withAmount(PRICE).withStatus(DepositStatus.COMPLETED).build();
            CheckoutSession session = aSession(service, deposit, IDEMPOTENCY_KEY);
            OrderRecord order = anOrder(service, IDEMPOTENCY_KEY);
            given(checkoutSessionRepository.findByDepositRequestIdForUpdate(DEPOSIT_ID))
                    .willReturn(Optional.of(session));
            given(depositRequestRepository.findByDepositCodeForUpdate(deposit.getDepositCode()))
                    .willReturn(Optional.of(deposit));
            given(orderRepository.findByUser_IdAndIdempotencyKey(USER_ID, IDEMPOTENCY_KEY))
                    .willReturn(Optional.of(order));

            // when
            CheckoutResponse response = checkoutService.completePaidDeposit(DEPOSIT_ID);

            // then — order được tạo ngay với đúng key idempotency của session
            assertThat(response.status()).isEqualTo(CheckoutStatus.ORDER_CREATED);
            assertThat(session.getStatus()).isEqualTo(CheckoutStatus.ORDER_CREATED);
            assertThat(response.order()).isNotNull();
            ArgumentCaptor<CreateOrderRequest> orderRequest = ArgumentCaptor.forClass(CreateOrderRequest.class);
            verify(orderService).createForCheckout(eq(USER_ID), orderRequest.capture(), eq(CHECKOUT_ID));
            assertThat(orderRequest.getValue().serviceId()).isEqualTo(service.getPublicId());
            assertThat(orderRequest.getValue().idempotencyKey()).isEqualTo(IDEMPOTENCY_KEY);
            assertThat(orderRequest.getValue().inputData()).isEqualTo(INPUT_DATA);
            verify(auditService).recordSystem(eq("CHECKOUT_ORDER_CREATED"), eq("CHECKOUT_SESSION"),
                    eq(CHECKOUT_ID), contains("orderId=99"));
        }

        @Test
        @DisplayName("session không có idempotencyKey → fallback 'checkout:<mã>' cho order, kèm couponCode")
        void fallsBackToCheckoutCodeAsIdempotencyKey_whenSessionHasNoKey() {
            // given — session tạo không key, đã áp coupon
            ServiceItem service = aService(ServiceType.MANUAL);
            DepositRequest deposit = DepositRequestBuilder.aDeposit(user).withId(DEPOSIT_ID)
                    .withAmount(PRICE).withStatus(DepositStatus.COMPLETED).build();
            CheckoutSession session = aSession(service, deposit, null);
            session.applyPricing(PRICE, new BigDecimal("0.00"), "SALE10");
            OrderRecord order = anOrder(service, "checkout:" + session.getCheckoutCode());
            given(checkoutSessionRepository.findByDepositRequestIdForUpdate(DEPOSIT_ID))
                    .willReturn(Optional.of(session));
            given(depositRequestRepository.findByDepositCodeForUpdate(deposit.getDepositCode()))
                    .willReturn(Optional.of(deposit));
            given(orderRepository.findByUser_IdAndIdempotencyKey(USER_ID, "checkout:" + session.getCheckoutCode()))
                    .willReturn(Optional.of(order));

            // when
            CheckoutResponse response = checkoutService.completePaidDeposit(DEPOSIT_ID);

            // then
            assertThat(response.status()).isEqualTo(CheckoutStatus.ORDER_CREATED);
            ArgumentCaptor<CreateOrderRequest> orderRequest = ArgumentCaptor.forClass(CreateOrderRequest.class);
            verify(orderService).createForCheckout(eq(USER_ID), orderRequest.capture(), eq(CHECKOUT_ID));
            assertThat(orderRequest.getValue().idempotencyKey())
                    .isEqualTo("checkout:" + session.getCheckoutCode());
            assertThat(orderRequest.getValue().couponCode()).isEqualTo("SALE10");
        }

        @Test
        @DisplayName("ACCOUNT_STOCK nhưng credential không còn dùng được → WALLET_CREDITED, thông báo user+admin, không tạo order")
        void marksWalletCredited_whenReservedCredentialNoLongerUsable() {
            // given
            ServiceItem service = aService(ServiceType.ACCOUNT_STOCK);
            DepositRequest deposit = DepositRequestBuilder.aDeposit(user).withId(DEPOSIT_ID)
                    .withAmount(PRICE).withStatus(DepositStatus.COMPLETED).build();
            CheckoutSession session = aSession(service, deposit, IDEMPOTENCY_KEY);
            given(checkoutSessionRepository.findByDepositRequestIdForUpdate(DEPOSIT_ID))
                    .willReturn(Optional.of(session));
            given(depositRequestRepository.findByDepositCodeForUpdate(deposit.getDepositCode()))
                    .willReturn(Optional.of(deposit));
            given(accountInventoryService.hasUsableReservation(eq(SERVICE_ID), eq(CHECKOUT_ID), eq(USER_ID),
                    any(Instant.class))).willReturn(false);
            given(messageSource.getMessage(eq("notification.checkout.wallet_credited.body"),
                    any(Object[].class), any(Locale.class))).willReturn("Đã hoàn tiền vào ví");
            given(messageSource.getMessage(eq("admin.notification.checkout.wallet_credited.title"),
                    nullable(Object[].class), any(Locale.class))).willReturn("Cảnh báo checkout");
            given(messageSource.getMessage(eq("admin.notification.checkout.wallet_credited.body"),
                    any(Object[].class), any(Locale.class))).willReturn("Không tạo được đơn");
            UserAccount admin = UserAccountBuilder.aUser().withId(777L).withRole(UserRole.ADMIN).build();
            given(userAccountRepository.findByRoleIn(any())).willReturn(List.of(admin));

            // when
            CheckoutResponse response = checkoutService.completePaidDeposit(DEPOSIT_ID);

            // then — tiền về ví nhưng không có order
            assertThat(response.status()).isEqualTo(CheckoutStatus.WALLET_CREDITED);
            assertThat(response.statusMessage()).isEqualTo("Đã hoàn tiền vào ví");
            verify(accountInventoryService).releaseReservationForCheckout(CHECKOUT_ID);
            verify(userNotificationService).createLocalized(eq(USER_ID),
                    eq("notification.checkout.wallet_credited.title"),
                    eq("notification.checkout.wallet_credited.body"),
                    isNull(), any(Object[].class), eq("DEPOSIT"), eq("/wallet"));
            verify(adminNotificationRepository).save(any(AdminNotification.class));
            verify(emailNotificationService).sendUserNotification(eq(admin), anyString(), anyString(),
                    eq("/admin/checkouts"));
            verify(auditService).recordSystem(eq("CHECKOUT_WALLET_CREDITED_WITHOUT_ORDER"),
                    eq("CHECKOUT_SESSION"), eq(CHECKOUT_ID), contains("serviceId=12"));
            verify(orderService, never()).createForCheckout(any(), any(), any());
        }
    }
}
