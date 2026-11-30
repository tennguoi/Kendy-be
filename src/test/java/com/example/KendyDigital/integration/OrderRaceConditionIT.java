package com.example.KendyDigital.integration;

import com.example.KendyDigital.dto.auth.request.AuthRegisterRequest;
import com.example.KendyDigital.dto.catalog.request.CreateServiceCategoryRequest;
import com.example.KendyDigital.dto.catalog.request.CreateServiceRequest;
import com.example.KendyDigital.dto.checkout.request.CreateServiceCheckoutRequest;
import com.example.KendyDigital.dto.coupon.request.UpsertCouponRequest;
import com.example.KendyDigital.dto.finance.request.ReprocessBankTransactionRequest;
import com.example.KendyDigital.dto.inventory.request.CreateAccountCredentialRequest;
import com.example.KendyDigital.dto.order.request.AdminOrderUpdateRequest;
import com.example.KendyDigital.dto.order.request.CreateOrderRequest;
import com.example.KendyDigital.dto.order.request.RefundOrderRequest;
import com.example.KendyDigital.dto.order.request.ReprocessOrderRequest;
import com.example.KendyDigital.dto.order.response.OrderResponse;
import com.example.KendyDigital.model.bank.BankTransaction;
import com.example.KendyDigital.model.bank.BankTransactionStatus;
import com.example.KendyDigital.model.catalog.ServiceCtaType;
import com.example.KendyDigital.model.catalog.ServiceStatus;
import com.example.KendyDigital.model.catalog.ServiceStockStatus;
import com.example.KendyDigital.model.catalog.ServiceType;
import com.example.KendyDigital.model.checkout.CheckoutStatus;
import com.example.KendyDigital.model.coupon.CouponType;
import com.example.KendyDigital.model.order.OrderRecord;
import com.example.KendyDigital.model.order.OrderStatus;
import com.example.KendyDigital.model.user.UserAccount;
import com.example.KendyDigital.model.user.UserRole;
import com.example.KendyDigital.model.user.UserStatus;
import com.example.KendyDigital.repository.AccountCredentialRepository;
import com.example.KendyDigital.repository.BankTransactionRepository;
import com.example.KendyDigital.repository.OrderRepository;
import com.example.KendyDigital.repository.ServiceCategoryRepository;
import com.example.KendyDigital.repository.ServiceItemRepository;
import com.example.KendyDigital.repository.UserAccountRepository;
import com.example.KendyDigital.service.auth.AuthService;
import com.example.KendyDigital.service.bank.AdminBankTxManagerService;
import com.example.KendyDigital.service.catalog.ServiceCatalogService;
import com.example.KendyDigital.service.catalog.ServiceCategoryService;
import com.example.KendyDigital.service.checkout.CheckoutService;
import com.example.KendyDigital.service.product_inventory.CouponService;
import com.example.KendyDigital.service.product_inventory.AccountInventoryService;
import com.example.KendyDigital.service.order.OrderService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Race condition trên hạ tầng thật: PostgreSQL 17 + Redis 7 (Testcontainers, Flyway V1–V11)
 * qua {@link AbstractIntegrationIT}. Logic test giữ nguyên như bản cũ.
 */
class OrderRaceConditionIT extends AbstractIntegrationIT {

    @Autowired private OrderService orderService;
    @Autowired private CheckoutService checkoutService;
    @Autowired private CouponService couponService;
    @Autowired private AdminBankTxManagerService bankTxManagerService;
    @Autowired private AccountInventoryService inventoryService;
    @Autowired private ServiceCatalogService catalogService;
    @Autowired private ServiceCategoryService categoryService;
    @Autowired private AuthService authService;
    @Autowired private UserAccountRepository userAccountRepository;
    @Autowired private ServiceItemRepository serviceItemRepository;
    @Autowired private ServiceCategoryRepository serviceCategoryRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private AccountCredentialRepository credentialRepository;
    @Autowired private BankTransactionRepository bankTransactionRepository;
    @Autowired private PlatformTransactionManager transactionManager;

    private UserAccount buyer1;
    private UserAccount buyer2;
    private UserAccount buyer3;
    private UserAccount adminUser;
    private Long stockServiceId;
    private UUID stockServicePublicId;
    private static final AtomicInteger counter = new AtomicInteger(0);
    /** PostgreSQL container được withReuse(true) nên DB dùng chung giữa các lần chạy —
     *  mọi giá trị có UNIQUE constraint (email, slug, coupon code, reference code) phải cộng salt theo lần chạy. */
    private static final String RUN_SALT = UUID.randomUUID().toString().substring(0, 8);

    @BeforeEach
    void setUp() {
        counter.incrementAndGet();
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> {
            buyer1 = createUser("buyer1_" + counter, "buyer1_" + counter + "-" + RUN_SALT + "@test.com");
            buyer2 = createUser("buyer2_" + counter, "buyer2_" + counter + "-" + RUN_SALT + "@test.com");
            buyer3 = createUser("buyer3_" + counter, "buyer3_" + counter + "-" + RUN_SALT + "@test.com");
            adminUser = createAdmin("admin_" + counter, "admin_" + counter + "-" + RUN_SALT + "@test.com");

            var catReq = new CreateServiceCategoryRequest("Cat " + counter, "cat-" + RUN_SALT + "-" + counter, null, 0, null, null, null, null, null, null, null);
            var cat = categoryService.create(adminUser.getId(), catReq);

            var svcReq = new CreateServiceRequest(
                    "Svc " + counter, "svc-" + RUN_SALT + "-" + counter,
                    "Short", "Full",
                    BigDecimal.valueOf(100_000), "100.000đ", BigDecimal.valueOf(50_000),
                    ServiceType.ACCOUNT_STOCK, null, null, ServiceStatus.ACTIVE, ServiceStockStatus.AVAILABLE,
                    ServiceCtaType.BUY_NOW, null, false, true, null,
                    "Req", "Benefits", "Notes", "24h", "7 days",
                    0, cat.id(), null, null,
                    null);
            var createdService = serviceItemRepository
                    .findByPublicId(catalogService.create(adminUser.getId(), svcReq).id())
                    .orElseThrow();
            stockServiceId = createdService.getId();
            stockServicePublicId = createdService.getPublicId();

            for (int i = 0; i < 2; i++) {
                inventoryService.create(adminUser.getId(), stockServicePublicId,
                        new CreateAccountCredentialRequest(
                                "login_" + counter + "_" + i, "pass_" + i,
                                null, null, null, null, null, null));
            }

            BigDecimal creditAmount = BigDecimal.valueOf(1_000_000).setScale(2, RoundingMode.HALF_UP);
            for (var buyer : List.of(buyer1, buyer2, buyer3)) {
                buyer.setBalance(creditAmount);
                userAccountRepository.save(buyer);
            }
        });
    }

    private UserAccount createUser(String username, String email) {
        var resp = authService.register(
                new AuthRegisterRequest(username, email, null, "password123"), null);
        var user = userAccountRepository.findByPublicId(resp.id()).orElseThrow();
        user.setStatus(UserStatus.ACTIVE);
        return userAccountRepository.save(user);
    }

    private UserAccount createAdmin(String username, String email) {
        var user = new UserAccount(username, email, null, "password123");
        user.setRole(UserRole.ADMIN);
        return userAccountRepository.save(user);
    }

    @Test
    @DisplayName("Concurrent purchase with limited credentials: at most available count should succeed")
    void concurrentPurchase_limitedCredentials_onlyAvailableSucceed() throws Exception {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        long available = tx.execute(s -> inventoryService.availableCount(stockServiceId));
        assertEquals(2L, available);

        int threadCount = 4;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CyclicBarrier barrier = new CyclicBarrier(threadCount);
        AtomicInteger successCount = new AtomicInteger(0);
        AtomicInteger failCount = new AtomicInteger(0);
        List<UserAccount> buyers = List.of(buyer1, buyer2, buyer3);

        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threadCount; i++) {
            UserAccount buyer = buyers.get(i % buyers.size());
            futures.add(executor.submit(() -> {
                try {
                    barrier.await(10, TimeUnit.SECONDS);
                    orderService.create(buyer.getId(),
                            new CreateOrderRequest(stockServicePublicId, null, null, null));
                    successCount.incrementAndGet();
                } catch (Exception e) {
                    failCount.incrementAndGet();
                }
            }));
        }

        for (Future<?> f : futures) {
            try { f.get(30, TimeUnit.SECONDS); } catch (Exception ignored) {}
        }
        executor.shutdown();

        long remainingAvailable = tx.execute(s -> inventoryService.availableCount(stockServiceId));
        assertTrue(successCount.get() <= 2, "At most 2 purchases should succeed (matching 2 available credentials)");
        assertTrue(successCount.get() >= 1, "At least 1 purchase should succeed");
        assertEquals(available - successCount.get(), remainingAvailable,
                "Taken credentials should match successful purchases");
    }

    @Test
    @DisplayName("Concurrent refund on same order: only first refund should succeed")
    void concurrentRefund_sameOrder_onlyFirstSucceeds() throws Exception {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        OrderResponse order = tx.execute(s -> orderService.create(buyer1.getId(),
                new CreateOrderRequest(stockServicePublicId, null, null, null)));
        assertNotNull(order);

        int threadCount = 3;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CyclicBarrier barrier = new CyclicBarrier(threadCount);
        AtomicInteger successCount = new AtomicInteger(0);

        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threadCount; i++) {
            futures.add(executor.submit(() -> {
                try {
                    barrier.await(10, TimeUnit.SECONDS);
                    orderService.refund(order.orderCode(), adminUser.getId(),
                            new RefundOrderRequest("Race refund"));
                    successCount.incrementAndGet();
                } catch (Exception ignored) {
                }
            }));
        }

        for (Future<?> f : futures) {
            try { f.get(30, TimeUnit.SECONDS); } catch (Exception ignored) {}
        }
        executor.shutdown();

        assertEquals(1, successCount.get(), "Only one refund should succeed");
        OrderRecord finalOrder = tx.execute(s ->
                orderRepository.findByOrderCodeForUpdate(order.orderCode()).orElseThrow());
        assertEquals(OrderStatus.REFUNDED, finalOrder.getStatus());
    }

    @Test
    @DisplayName("Concurrent reprocess on refunded order: at most one should succeed")
    void concurrentReprocess_onlyFirstSucceeds() throws Exception {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        OrderResponse order = tx.execute(s -> orderService.create(buyer1.getId(),
                new CreateOrderRequest(stockServicePublicId, null, null, null)));
        assertNotNull(order);

        tx.executeWithoutResult(s -> {
            orderService.refund(order.orderCode(), adminUser.getId(),
                    new RefundOrderRequest("Initial refund"));
        });

        int threadCount = 3;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CyclicBarrier barrier = new CyclicBarrier(threadCount);
        AtomicInteger successCount = new AtomicInteger(0);

        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threadCount; i++) {
            futures.add(executor.submit(() -> {
                try {
                    barrier.await(10, TimeUnit.SECONDS);
                    orderService.reprocess(order.orderCode(), adminUser.getId(),
                            new ReprocessOrderRequest("Race reprocess"));
                    successCount.incrementAndGet();
                } catch (Exception ignored) {
                }
            }));
        }

        for (Future<?> f : futures) {
            try { f.get(30, TimeUnit.SECONDS); } catch (Exception ignored) {}
        }
        executor.shutdown();

        assertTrue(successCount.get() <= 1, "At most one reprocess should succeed");
    }

    @Test
    @DisplayName("Concurrent credential replacement for warranty: first replacement succeeds")
    void concurrentCredentialReplace_forWarranty_firstSucceeds() throws Exception {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        // Order is auto-completed with credential delivery during create() for ACCOUNT_STOCK
        OrderResponse order = tx.execute(s -> orderService.create(buyer1.getId(),
                new CreateOrderRequest(stockServicePublicId, null, null, null)));
        assertNotNull(order);
        assertEquals(OrderStatus.COMPLETED.name(), order.status().name());

        int threadCount = 3;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CyclicBarrier barrier = new CyclicBarrier(threadCount);
        AtomicInteger successCount = new AtomicInteger(0);

        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threadCount; i++) {
            futures.add(executor.submit(() -> {
                try {
                    barrier.await(10, TimeUnit.SECONDS);
                    tx.executeWithoutResult(s -> {
                        OrderRecord lockedOrder = orderRepository
                                .findByOrderCodeForUpdate(order.orderCode()).orElseThrow();
                        inventoryService.replaceForOrder(adminUser.getId(), lockedOrder, null);
                    });
                    successCount.incrementAndGet();
                } catch (Exception ignored) {
                }
            }));
        }

        for (Future<?> f : futures) {
            try { f.get(30, TimeUnit.SECONDS); } catch (Exception ignored) {}
        }
        executor.shutdown();

        assertEquals(1, successCount.get(), "Only one credential replacement should succeed");
    }

    @Test
    @DisplayName("Wallet purchase applies coupon discount and enforces per-user limit")
    void walletPurchase_withCoupon_appliesDiscountAndUserLimit() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        // App chuẩn hóa coupon code thành chữ HOA — tạo code HOA ngay từ đầu để assert khớp
        // (RUN_SALT từ UUID là chữ thường).
        String couponCode = ("SAVE10-" + RUN_SALT + "-" + counter.get()).toUpperCase(java.util.Locale.ROOT);

        tx.executeWithoutResult(s -> couponService.create(adminUser.getId(), new UpsertCouponRequest(
                couponCode,
                "Save 10 percent",
                CouponType.PERCENT,
                BigDecimal.valueOf(10),
                BigDecimal.valueOf(20_000),
                BigDecimal.valueOf(50_000),
                10,
                1,
                null,
                null,
                null,
                stockServicePublicId,
                "Test coupon")));

        OrderResponse order = tx.execute(s -> orderService.create(buyer1.getId(),
                new CreateOrderRequest(stockServicePublicId, null, null, couponCode)));

        assertNotNull(order);
        assertEquals(new BigDecimal("100000.00"), order.originalAmount());
        assertEquals(new BigDecimal("10000.00"), order.discountAmount());
        assertEquals(new BigDecimal("90000.00"), order.amount());
        assertEquals(couponCode, order.couponCode());

        assertThrows(Exception.class, () -> tx.execute(s -> orderService.create(buyer1.getId(),
                new CreateOrderRequest(stockServicePublicId, null, null, couponCode))));
    }

    @Test
    @DisplayName("Concurrent purchase with limited coupon: at most usageLimit purchases with coupon should succeed")
    void concurrentPurchase_limitedCoupon_onlyUsageLimitSucceeds() throws Exception {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        String couponCode = "FLASH-" + RUN_SALT + "-" + counter.incrementAndGet();

        UUID manualServiceId = tx.execute(s -> {
            var catReq = new CreateServiceCategoryRequest("CatCoupon " + counter.get(), "cat-coupon-" + RUN_SALT + "-" + counter.get(), null, 0, null, null, null, null, null, null, null);
            var cat = categoryService.create(adminUser.getId(), catReq);
            var svcReq = new CreateServiceRequest(
                    "Manual Svc " + counter.get(), "manual-svc-" + RUN_SALT + "-" + counter.get(),
                    "Short", "Full",
                    BigDecimal.valueOf(100_000), "100.000đ", BigDecimal.valueOf(50_000),
                    ServiceType.MANUAL, null, null, ServiceStatus.ACTIVE, ServiceStockStatus.AVAILABLE,
                    ServiceCtaType.BUY_NOW, null, false, true, null,
                    "Req", "Benefits", "Notes", "24h", "7 days",
                    0, cat.id(), null, null,
                    null);
            UUID sId = serviceItemRepository
                    .findByPublicId(catalogService.create(adminUser.getId(), svcReq).id())
                    .orElseThrow().getPublicId();

            couponService.create(adminUser.getId(), new UpsertCouponRequest(
                    couponCode,
                    "Flash Sale Coupon",
                    CouponType.PERCENT,
                    BigDecimal.valueOf(10),
                    BigDecimal.valueOf(20_000),
                    BigDecimal.valueOf(50_000),
                    2,
                    1,
                    null,
                    null,
                    null,
                    sId,
                    "Flash coupon"));
            return sId;
        });

        int threadCount = 3;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CyclicBarrier barrier = new CyclicBarrier(threadCount);
        AtomicInteger successCount = new AtomicInteger(0);
        AtomicInteger failCount = new AtomicInteger(0);
        List<UserAccount> buyers = List.of(buyer1, buyer2, buyer3);

        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threadCount; i++) {
            UserAccount buyer = buyers.get(i);
            futures.add(executor.submit(() -> {
                try {
                    barrier.await(10, TimeUnit.SECONDS);
                    orderService.create(buyer.getId(),
                            new CreateOrderRequest(manualServiceId, null, null, couponCode));
                    successCount.incrementAndGet();
                } catch (Exception e) {
                    failCount.incrementAndGet();
                }
            }));
        }

        for (Future<?> f : futures) {
            try { f.get(30, TimeUnit.SECONDS); } catch (Exception ignored) {}
        }
        executor.shutdown();

        assertEquals(2, successCount.get(), "Exactly 2 purchases should succeed matching coupon usageLimit=2");
        assertEquals(1, failCount.get(), "The 3rd buyer should fail because coupon is out of stock");
    }

    @Test
    @DisplayName("Bank checkout keeps reserved credential and creates order after reprocess")
    void bankCheckout_reservedCredential_reprocessCreatesOrder() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        var checkout = tx.execute(s -> checkoutService.createServiceCheckout(buyer1.getId(),
                new CreateServiceCheckoutRequest(stockServicePublicId, null, "checkout-bank-" + counter.get(), null)));
        assertNotNull(checkout);
        assertEquals(CheckoutStatus.PENDING_PAYMENT, checkout.status());
        assertEquals(1L, tx.execute(s -> inventoryService.availableCount(stockServiceId)).longValue());

        UUID bankTransactionId = insertBankTransaction(
                checkout.deposit().depositCode(),
                checkout.amount(),
                "bank-checkout-" + counter.get());

        var reprocessed = tx.execute(s -> bankTxManagerService.reprocessBankTransaction(
                adminUser.getId(),
                bankTransactionId,
                new ReprocessBankTransactionRequest(checkout.deposit().depositCode(), "Test bank reprocess")));
        assertNotNull(reprocessed);
        assertEquals(BankTransactionStatus.CREDITED, reprocessed.status());
        assertNotNull(reprocessed.walletTransactionId());

        var refreshed = tx.execute(s -> checkoutService.getStatus(buyer1.getId(), checkout.checkoutCode()));
        assertEquals(CheckoutStatus.ORDER_CREATED, refreshed.status());
        assertNotNull(refreshed.order());
        assertEquals(OrderStatus.COMPLETED, refreshed.order().status());
        assertEquals(1L, tx.execute(s -> inventoryService.availableCount(stockServiceId)).longValue());

        OrderRecord order = tx.execute(s -> orderRepository
                .findByOrderCodeForUpdate(refreshed.order().orderCode()).orElseThrow());
        assertNotNull(order.getDeliveredCredential());
        assertEquals(buyer1.getId(), order.getDeliveredCredential().getDeliveredToUser().getId());
        assertNull(order.getDeliveredCredential().getReservedCheckout());
    }

    @Test
    @DisplayName("Concurrent bank reprocess on same transaction credits only once")
    void concurrentBankReprocess_sameTransaction_onlyFirstCredits() throws Exception {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        var checkout = tx.execute(s -> checkoutService.createServiceCheckout(buyer2.getId(),
                new CreateServiceCheckoutRequest(stockServicePublicId, null, "checkout-race-" + counter.get(), null)));
        UUID bankTransactionId = insertBankTransaction(
                checkout.deposit().depositCode(),
                checkout.amount(),
                "bank-race-" + counter.get());

        int threadCount = 3;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CyclicBarrier barrier = new CyclicBarrier(threadCount);
        AtomicInteger successCount = new AtomicInteger(0);

        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threadCount; i++) {
            futures.add(executor.submit(() -> {
                try {
                    barrier.await(10, TimeUnit.SECONDS);
                    bankTxManagerService.reprocessBankTransaction(
                            adminUser.getId(),
                            bankTransactionId,
                            new ReprocessBankTransactionRequest(checkout.deposit().depositCode(),
                                    "Race bank reprocess"));
                    successCount.incrementAndGet();
                } catch (Exception ignored) {
                }
            }));
        }

        for (Future<?> f : futures) {
            try { f.get(30, TimeUnit.SECONDS); } catch (Exception ignored) {}
        }
        executor.shutdown();

        assertEquals(1, successCount.get(), "Only one bank reprocess should credit the wallet");
        var bankTransaction = tx.execute(s -> bankTransactionRepository.findByPublicId(bankTransactionId).orElseThrow());
        assertEquals(BankTransactionStatus.CREDITED, bankTransaction.getStatus());
        assertNotNull(bankTransaction.getWalletTransaction());
    }

    private UUID insertBankTransaction(String depositCode, BigDecimal amount, String referenceCode) {
        try {
            // reference_code và sepay_id đều có UNIQUE constraint trên DB dùng chung nhiều lần chạy
            String uniqueReference = referenceCode + "-" + RUN_SALT;
            Constructor<BankTransaction> constructor = BankTransaction.class.getDeclaredConstructor();
            constructor.setAccessible(true);
            BankTransaction transaction = constructor.newInstance();
            var sepayIdField = BankTransaction.class.getDeclaredField("sepayId");
            sepayIdField.setAccessible(true);
            sepayIdField.set(transaction, Math.abs(uniqueReference.hashCode()) + 10_000L);
            var gatewayField = BankTransaction.class.getDeclaredField("gateway");
            gatewayField.setAccessible(true);
            gatewayField.set(transaction, "MBBank");
            var bankNameField = BankTransaction.class.getDeclaredField("bankName");
            bankNameField.setAccessible(true);
            bankNameField.set(transaction, "MBBank");
            var accountNumberField = BankTransaction.class.getDeclaredField("accountNumber");
            accountNumberField.setAccessible(true);
            accountNumberField.set(transaction, "0123456789");
            var transactionDateField = BankTransaction.class.getDeclaredField("transactionDate");
            transactionDateField.setAccessible(true);
            transactionDateField.set(transaction, Instant.now());
            var transferTypeField = BankTransaction.class.getDeclaredField("transferType");
            transferTypeField.setAccessible(true);
            transferTypeField.set(transaction, "IN");
            var transferAmountField = BankTransaction.class.getDeclaredField("transferAmount");
            transferAmountField.setAccessible(true);
            transferAmountField.set(transaction, amount);
            var accumulatedField = BankTransaction.class.getDeclaredField("accumulated");
            accumulatedField.setAccessible(true);
            accumulatedField.set(transaction, amount);
            var codeField = BankTransaction.class.getDeclaredField("code");
            codeField.setAccessible(true);
            codeField.set(transaction, depositCode);
            var contentField = BankTransaction.class.getDeclaredField("content");
            contentField.setAccessible(true);
            contentField.set(transaction, "Thanh toan " + depositCode);
            var referenceCodeField = BankTransaction.class.getDeclaredField("referenceCode");
            referenceCodeField.setAccessible(true);
            referenceCodeField.set(transaction, uniqueReference);
            var statusField = BankTransaction.class.getDeclaredField("status");
            statusField.setAccessible(true);
            statusField.set(transaction, BankTransactionStatus.NEW);
            var rawPayloadField = BankTransaction.class.getDeclaredField("rawPayload");
            rawPayloadField.setAccessible(true);
            rawPayloadField.set(transaction, "{}");
            var receivedAtField = BankTransaction.class.getDeclaredField("receivedAt");
            receivedAtField.setAccessible(true);
            receivedAtField.set(transaction, Instant.now());
            return bankTransactionRepository.saveAndFlush(transaction).getPublicId();
        } catch (Exception exception) {
            throw new IllegalStateException("Cannot create test bank transaction", exception);
        }
    }

    @Test
    @DisplayName("Order creation with same idempotency key returns existing order and charges only once")
    void orderIdempotency_sameKey_returnsExistingOrderWithoutDoubleCharging() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        String idempotencyKey = "idemp-" + counter.incrementAndGet();

        BigDecimal initialBalance = tx.execute(s ->
                userAccountRepository.findById(buyer1.getId()).orElseThrow().getBalance());

        OrderResponse firstOrder = tx.execute(s -> orderService.create(buyer1.getId(),
                new CreateOrderRequest(stockServicePublicId, null, idempotencyKey, null)));
        assertNotNull(firstOrder);

        BigDecimal balanceAfterFirst = tx.execute(s ->
                userAccountRepository.findById(buyer1.getId()).orElseThrow().getBalance());
        assertEquals(new BigDecimal("100000.00"), initialBalance.subtract(balanceAfterFirst));

        OrderResponse secondOrder = tx.execute(s -> orderService.create(buyer1.getId(),
                new CreateOrderRequest(stockServicePublicId, null, idempotencyKey, null)));
        assertNotNull(secondOrder);

        assertEquals(firstOrder.orderCode(), secondOrder.orderCode());
        assertEquals(firstOrder.id(), secondOrder.id());

        BigDecimal balanceAfterSecond = tx.execute(s ->
                userAccountRepository.findById(buyer1.getId()).orElseThrow().getBalance());
        assertEquals(balanceAfterFirst, balanceAfterSecond);
    }

    @Test
    @DisplayName("Concurrent order creation with same idempotency key: all threads receive the exact same order")
    void concurrentOrderCreation_sameIdempotencyKey_singleOrderAndSingleCharge() throws Exception {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        String idempotencyKey = "race-idemp-" + counter.incrementAndGet();

        BigDecimal initialBalance = tx.execute(s ->
                userAccountRepository.findById(buyer1.getId()).orElseThrow().getBalance());

        int threadCount = 4;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CyclicBarrier barrier = new CyclicBarrier(threadCount);
        List<OrderResponse> orders = new CopyOnWriteArrayList<>();
        AtomicInteger failCount = new AtomicInteger(0);

        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threadCount; i++) {
            futures.add(executor.submit(() -> {
                try {
                    barrier.await(10, TimeUnit.SECONDS);
                    OrderResponse resp = orderService.create(buyer1.getId(),
                            new CreateOrderRequest(stockServicePublicId, null, idempotencyKey, null));
                    orders.add(resp);
                } catch (Exception e) {
                    failCount.incrementAndGet();
                }
            }));
        }

        for (Future<?> f : futures) {
            try { f.get(30, TimeUnit.SECONDS); } catch (Exception ignored) {}
        }
        executor.shutdown();

        assertFalse(orders.isEmpty(), "At least one order must be returned");
        String firstOrderCode = orders.get(0).orderCode();
        for (OrderResponse o : orders) {
            assertEquals(firstOrderCode, o.orderCode(), "All returned orders must share the same orderCode");
        }

        BigDecimal finalBalance = tx.execute(s ->
                userAccountRepository.findById(buyer1.getId()).orElseThrow().getBalance());
        assertEquals(new BigDecimal("100000.00"), initialBalance.subtract(finalBalance),
                "Balance must only be debited once regardless of concurrency");
    }

    @Test
    @DisplayName("Checkout creation with same idempotency key returns same checkout session and does not duplicate deposit")
    void checkoutIdempotency_sameKey_returnsSameCheckoutSession() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        String idempotencyKey = "checkout-idemp-" + counter.incrementAndGet();

        var firstCheckout = tx.execute(s -> checkoutService.createServiceCheckout(buyer2.getId(),
                new CreateServiceCheckoutRequest(stockServicePublicId, null, idempotencyKey, null)));
        assertNotNull(firstCheckout);

        var secondCheckout = tx.execute(s -> checkoutService.createServiceCheckout(buyer2.getId(),
                new CreateServiceCheckoutRequest(stockServicePublicId, null, idempotencyKey, null)));
        assertNotNull(secondCheckout);

        assertEquals(firstCheckout.checkoutCode(), secondCheckout.checkoutCode());
        assertEquals(firstCheckout.deposit().depositCode(), secondCheckout.deposit().depositCode());
    }
}
