package com.example.KendyDigital.service.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import com.example.KendyDigital.common.CodeGenerator;
import com.example.KendyDigital.dto.coupon.AppliedCoupon;
import com.example.KendyDigital.dto.order.request.AdminOrderUpdateRequest;
import com.example.KendyDigital.dto.order.request.BulkRefundOrdersRequest;
import com.example.KendyDigital.dto.order.request.CancelOrderRequest;
import com.example.KendyDigital.dto.order.request.CreateOrderRequest;
import com.example.KendyDigital.dto.order.request.ExtendOrderRequest;
import com.example.KendyDigital.dto.order.request.ManualOrderTaskStatusRequest;
import com.example.KendyDigital.dto.order.request.ManualOrderWorkflowRequest;
import com.example.KendyDigital.dto.order.request.OrderNoteRequest;
import com.example.KendyDigital.dto.order.request.RefundOrderRequest;
import com.example.KendyDigital.dto.order.request.ReprocessOrderRequest;
import com.example.KendyDigital.dto.order.response.OrderResponse;
import com.example.KendyDigital.model.catalog.ServiceCtaType;
import com.example.KendyDigital.model.catalog.ServiceItem;
import com.example.KendyDigital.model.catalog.ServiceStatus;
import com.example.KendyDigital.model.catalog.ServiceStockStatus;
import com.example.KendyDigital.model.catalog.ServiceType;
import com.example.KendyDigital.model.inventory.AccountCredential;
import com.example.KendyDigital.model.inventory.AccountCredentialStatus;
import com.example.KendyDigital.model.order.ManualWorkflowStatus;
import com.example.KendyDigital.model.order.OrderRecord;
import com.example.KendyDigital.model.order.OrderStatus;
import com.example.KendyDigital.model.ticket.Ticket;
import com.example.KendyDigital.model.user.UserAccount;
import com.example.KendyDigital.model.user.UserRole;
import com.example.KendyDigital.model.user.UserStatus;
import com.example.KendyDigital.model.wallet.WalletTransaction;
import com.example.KendyDigital.model.wallet.WalletTransactionDirection;
import com.example.KendyDigital.model.wallet.WalletTransactionType;
import com.example.KendyDigital.repository.OrderEventRepository;
import com.example.KendyDigital.repository.OrderRepository;
import com.example.KendyDigital.repository.ServiceItemRepository;
import com.example.KendyDigital.repository.UserAccountRepository;
import com.example.KendyDigital.service.audit.AuditService;
import com.example.KendyDigital.service.notification.UserNotificationService;
import com.example.KendyDigital.service.order.helper.ManualOrderSupportService;
import com.example.KendyDigital.service.order.impl.AdminOrderManagerServiceImpl;
import com.example.KendyDigital.service.order.impl.OrderServiceImpl;
import com.example.KendyDigital.service.product_inventory.AccountInventoryService;
import com.example.KendyDigital.service.product_inventory.CouponService;
import com.example.KendyDigital.service.product_inventory.EntitlementService;
import com.example.KendyDigital.service.wallet.WalletLedgerService;
import com.example.KendyDigital.testsupport.builder.UserAccountBuilder;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Unit test vòng đời đơn hàng — {@link OrderServiceImpl} (21 method của OrderService).
 *
 * <p>Lưu ý cấu trúc: các method admin ({@code complete/fail/cancelByAdmin/refund/extend/reprocess/
 * updateManualWorkflow/updateManualTask/bulkRefund/updateAdminNote/updateUserNote/listForAdmin/...})
 * của OrderServiceImpl là ủy quyền 1:1 sang {@link AdminOrderManagerServiceImpl}. Vì vậy test
 * dựng delegate THẬT (dây bằng cùng các mock ở ranh giới ngoài: repository, WalletLedgerService,
 * inventory, notification, audit, coupon, entitlement, task) để test hành vi nghiệp vụ thật
 * (hoàn tiền vào ví, guard status...) đi qua facade OrderService — đúng nguyên tắc
 * "service nội bộ: ưu tiên dùng thật nếu vô hại" của kế hoạch test.
 * Các dependency ngoài đều là mock; ObjectMapper dùng thật (chỉ serialize JSON vô hại).</p>
 *
 * <p>Optimistic locking {@code @Version} KHÔNG test ở đây (cần DB thật) — đã có
 * {@code OrderRaceConditionIT} lo.</p>
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("OrderServiceImpl — vòng đời đơn hàng (create → tra cứu → huỷ/hoàn tiền → admin vận hành)")
class OrderServiceImplTest {

    private static final Long USER_ID = 42L;
    private static final Long OTHER_USER_ID = 999L;
    private static final Long ADMIN_ID = 7L;
    private static final Long ORDER_ID = 101L;
    private static final Long SERVICE_ID = 55L;
    private static final Long STOCK_SERVICE_ID = 56L;
    private static final Long PURCHASE_TX_ID = 501L;
    private static final Long REFUND_TX_ID = 502L;
    private static final Long CHECKOUT_ID = 777L;
    private static final BigDecimal PRICE = new BigDecimal("100000.00");

    @Mock
    private OrderRepository orderRepository;
    @Mock
    private UserAccountRepository userAccountRepository;
    @Mock
    private ServiceItemRepository serviceItemRepository;
    @Mock
    private WalletLedgerService walletLedgerService;
    @Mock
    private CodeGenerator codeGenerator;
    @Mock
    private AuditService auditService;
    @Mock
    private UserNotificationService userNotificationService;
    @Mock
    private AccountInventoryService accountInventoryService;
    @Mock
    private CouponService couponService;
    @Mock
    private OrderEventRepository orderEventRepository;
    @Mock
    private EntitlementService entitlementService;
    @Mock
    private ManualOrderTaskService manualOrderTaskService;
    @Mock
    private ManualOrderSupportService manualOrderSupportService;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private OrderServiceImpl orderService;

    private UserAccount user;
    private ServiceItem service;

    @BeforeEach
    void setUp() {
        user = UserAccountBuilder.aUser().withId(USER_ID).withBalance(500_000).build();
        service = manualService();

        // toResponse() của mọi luồng thành công cần tasks; test lỗi không chạm tới
        // → dùng lenient() cho stub chung này (theo quy tắc Mockito của kế hoạch test).
        lenient().when(manualOrderTaskService.findTasksForOrder(any())).thenReturn(List.of());

        // Delegate admin THẬT — dùng chung các mock ở ranh giới ngoài (xem javadoc class).
        AdminOrderManagerService adminOrderManagerService = new AdminOrderManagerServiceImpl(
                orderRepository, userAccountRepository, orderEventRepository, walletLedgerService,
                auditService, entitlementService, userNotificationService, manualOrderTaskService);

        orderService = new OrderServiceImpl(orderRepository, userAccountRepository, serviceItemRepository,
                walletLedgerService, codeGenerator, auditService, objectMapper, userNotificationService,
                accountInventoryService, couponService, orderEventRepository, entitlementService,
                manualOrderTaskService, manualOrderSupportService, adminOrderManagerService);
    }

    // ---------------------------------------------------------------------
    // Fixture helpers
    // ---------------------------------------------------------------------

    private ServiceItem manualService() {
        ServiceItem item = new ServiceItem("Netflix Premium 1 tháng", "netflix-premium-" + suffix(),
                "mô tả ngắn", "mô tả dài", PRICE, ServiceType.MANUAL, ServiceStatus.ACTIVE);
        ReflectionTestUtils.setField(item, "id", SERVICE_ID);
        return item;
    }

    private ServiceItem stockService() {
        ServiceItem item = new ServiceItem("Tài khoản Netflix sẵn", "netflix-stock-" + suffix(),
                "mô tả ngắn", "mô tả dài", PRICE, ServiceType.ACCOUNT_STOCK, ServiceStatus.ACTIVE);
        ReflectionTestUtils.setField(item, "id", STOCK_SERVICE_ID);
        return item;
    }

    private AccountCredential credentialOf(ServiceItem stockService) {
        AccountCredential credential = new AccountCredential(stockService,
                "acc-" + suffix() + "@stock.local", "secret-payload", null, null, null, null, null, null);
        ReflectionTestUtils.setField(credential, "id", 601L);
        return credential;
    }

    /** Order tồn tại sẵn trong DB (dùng cho cancel/refund/complete/...). Mặc định PROCESSING. */
    private OrderRecord orderOf(UserAccount owner, ServiceItem item, OrderStatus status) {
        return orderOf(owner, item, status, ORDER_ID);
    }

    private OrderRecord orderOf(UserAccount owner, ServiceItem item, OrderStatus status, Long id) {
        OrderRecord order = new OrderRecord("OD" + suffix().toUpperCase(), owner, item, PRICE, null, null);
        ReflectionTestUtils.setField(order, "id", id);
        if (status != OrderStatus.PROCESSING) {
            ReflectionTestUtils.setField(order, "status", status);
        }
        return order;
    }

    private WalletTransaction purchaseTx() {
        return ledgerTx(WalletTransactionType.PURCHASE, WalletTransactionDirection.DEBIT, PURCHASE_TX_ID);
    }

    private WalletTransaction refundTx() {
        return ledgerTx(WalletTransactionType.REFUND, WalletTransactionDirection.CREDIT, REFUND_TX_ID);
    }

    private WalletTransaction ledgerTx(WalletTransactionType type, WalletTransactionDirection direction, Long id) {
        WalletTransaction tx = new WalletTransaction("WT-" + suffix(), user, type, direction, PRICE,
                new BigDecimal("500000.00"), new BigDecimal("400000.00"), "ORDER", ORDER_ID, "test", null);
        ReflectionTestUtils.setField(tx, "id", id);
        return tx;
    }

    private CreateOrderRequest createRequest(ServiceItem item) {
        return new CreateOrderRequest(item.getPublicId(), null, null, null);
    }

    private CreateOrderRequest createRequest(ServiceItem item, String idempotencyKey) {
        return new CreateOrderRequest(item.getPublicId(), null, idempotencyKey, null);
    }

    private void userLoads() {
        given(userAccountRepository.findByIdForUpdate(USER_ID)).willReturn(Optional.of(user));
    }

    private void serviceLoads(ServiceItem item) {
        given(serviceItemRepository.findByPublicId(item.getPublicId())).willReturn(Optional.of(item));
    }

    /** Không dùng coupon — applyForPurchase trả về coupon "rỗng" (giảm 0đ). */
    private void noCouponApplied(ServiceItem item) {
        given(couponService.applyForPurchase(user, item, PRICE, null))
                .willReturn(new AppliedCoupon(null, PRICE, BigDecimal.ZERO.setScale(2), PRICE));
    }

    /** Sinh order code duy nhất và stub vòng lặp uniqueness của nextOrderCode(). */
    private String uniqueOrderCodeAssigned() {
        String code = "OD" + suffix().toUpperCase();
        given(codeGenerator.generate("OD", 10)).willReturn(code);
        given(orderRepository.existsByOrderCode(code)).willReturn(false);
        return code;
    }

    /** Giả lập JPA save gán id (để order.getId() dùng làm referenceId của giao dịch ví). */
    private void saveAssignsId() {
        given(orderRepository.save(any(OrderRecord.class))).willAnswer(invocation -> {
            OrderRecord order = invocation.getArgument(0);
            if (order.getId() == null) {
                ReflectionTestUtils.setField(order, "id", ORDER_ID);
            }
            return order;
        });
    }

    private void walletDebits(String orderCode) {
        given(walletLedgerService.debit(USER_ID, PRICE, WalletTransactionType.PURCHASE, "ORDER",
                ORDER_ID, "Purchase order " + orderCode, null)).willReturn(purchaseTx());
    }

    /** Luồng MANUAL tạo ticket hỗ trợ — order được dựng bên trong service nên phải stub bằng matcher any(). */
    private void supportTicketCreated() {
        given(manualOrderSupportService.createManualOrderTicket(any(OrderRecord.class), any(UserAccount.class)))
                .willReturn(mock(Ticket.class));
    }

    private String suffix() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private static Stream<Arguments> unpurchasableServices() {
        return Stream.of(
                Arguments.of("service bị tắt (không ACTIVE)",
                        (Consumer<ServiceItem>) item -> item.changeStatus(ServiceStatus.INACTIVE),
                        HttpStatus.FORBIDDEN, "Service is not active"),
                Arguments.of("service hết hàng",
                        (Consumer<ServiceItem>) item -> item.updatePricingMetadata(
                                ServiceStockStatus.OUT_OF_STOCK, ServiceCtaType.BUY_NOW, null, false, true),
                        HttpStatus.CONFLICT, "out of stock"),
                Arguments.of("service chỉ tư vấn (CONSULTING_ONLY)",
                        (Consumer<ServiceItem>) item -> item.updatePricingMetadata(
                                ServiceStockStatus.CONSULTING_ONLY, ServiceCtaType.BUY_NOW, null, false, true),
                        HttpStatus.CONFLICT, "requires consultation"),
                Arguments.of("CTA không phải mua ngay (CONTACT)",
                        (Consumer<ServiceItem>) item -> item.updatePricingMetadata(
                                ServiceStockStatus.AVAILABLE, ServiceCtaType.CONTACT, null, false, true),
                        HttpStatus.CONFLICT, "requires consultation"),
                Arguments.of("giá bằng 0đ",
                        (Consumer<ServiceItem>) item -> item.updatePrice(BigDecimal.ZERO),
                        HttpStatus.BAD_REQUEST, "price must be greater than zero"));
    }

    // ---------------------------------------------------------------------
    // Tests
    // ---------------------------------------------------------------------

    @Nested
    @DisplayName(" khuỷu tạo đơn (create) ")
    class Create {

        @Test
        @DisplayName("đủ tiền → trừ ví qua WalletLedgerService (PURCHASE), tạo order PROCESSING đầy đủ side-effect")
        void createManualOrder_withSufficientBalance_debitsWallet_andCreatesProcessingOrder() {
            // given
            userLoads();
            serviceLoads(service);
            noCouponApplied(service);
            String orderCode = uniqueOrderCodeAssigned();
            saveAssignsId();
            walletDebits(orderCode);
            supportTicketCreated();

            // when
            OrderResponse response = orderService.create(USER_ID, createRequest(service));

            // then — order PROCESSING với đúng số tiền
            assertThat(response.status()).isEqualTo(OrderStatus.PROCESSING);
            assertThat(response.orderCode()).isEqualTo(orderCode);
            assertThat(response.amount()).isEqualByComparingTo(PRICE);
            assertThat(response.originalAmount()).isEqualByComparingTo(PRICE);
            assertThat(response.discountAmount()).isEqualByComparingTo(BigDecimal.ZERO);
            assertThat(response.idempotencyKey()).isNull();

            // then — ví bị trừ đúng một lần, type PURCHASE, tham chiếu order
            verify(walletLedgerService).debit(USER_ID, PRICE, WalletTransactionType.PURCHASE, "ORDER",
                    ORDER_ID, "Purchase order " + orderCode, null);

            // then — event tạo đơn, workflow thủ công, entitlement, audit, thông báo
            verify(orderEventRepository).save(argThat(event ->
                    event.getToStatus() == OrderStatus.PROCESSING
                            && "Order created".equals(event.getNote())));
            verify(manualOrderTaskService).createDefaultTasks(any(OrderRecord.class));
            verify(entitlementService).createForOrder(any(OrderRecord.class), isNull());
            verify(auditService).recordSystem(eq("ORDER_PURCHASED"), eq("ORDER"), eq(ORDER_ID),
                    contains("walletTransactionId=" + PURCHASE_TX_ID));
            verify(userNotificationService).createLocalized(eq(USER_ID),
                    eq("notification.order.manual_created.title"),
                    eq("notification.order.manual_created.body"),
                    isNull(), any(), eq("ORDER"), contains("/orders/"));
        }

        @Test
        @DisplayName("service ACCOUNT_STOCK còn hàng → tự giao credential, order COMPLETED, kho cạn thì đánh dấu OUT_OF_STOCK")
        void createAccountStockOrder_autoDeliversCredential_completesOrder_andMarksStockEmpty() {
            // given
            ServiceItem stock = stockService();
            userLoads();
            serviceLoads(stock);
            noCouponApplied(stock);
            String orderCode = uniqueOrderCodeAssigned();
            saveAssignsId();
            walletDebits(orderCode);
            AccountCredential credential = credentialOf(stock);
            given(accountInventoryService.availableCount(STOCK_SERVICE_ID)).willReturn(1L, 0L);
            given(accountInventoryService.takeAvailableForOrder(STOCK_SERVICE_ID)).willReturn(credential);

            // when
            OrderResponse response = orderService.create(USER_ID, createRequest(stock));

            // then — giao credential tự động → order COMPLETED kèm thông tin delivery
            assertThat(response.status()).isEqualTo(OrderStatus.COMPLETED);
            assertThat(response.delivery()).isNotNull();
            assertThat(response.delivery().loginIdentifier()).isEqualTo(credential.getLoginIdentifier());
            assertThat(credential.getStatus()).isEqualTo(AccountCredentialStatus.DELIVERED);

            // then — lấy credential từ kho; kho về 0 → service chuyển OUT_OF_STOCK
            verify(accountInventoryService).takeAvailableForOrder(STOCK_SERVICE_ID);
            assertThat(stock.getStockStatus()).isEqualTo(ServiceStockStatus.OUT_OF_STOCK);
            verify(entitlementService).createForOrder(any(OrderRecord.class), same(credential));
            verify(userNotificationService).createLocalized(eq(USER_ID),
                    eq("notification.order.credential_delivered.title"),
                    eq("notification.order.credential_delivered.body"),
                    isNull(), any(), eq("ORDER"), eq("/locker"));
        }

        @Test
        @DisplayName("createForCheckout (ACCOUNT_STOCK) → dùng credential đã reserve cho checkout, không lấy từ kho chung")
        void createForCheckout_usesCredentialReservedForCheckout() {
            // given
            ServiceItem stock = stockService();
            userLoads();
            serviceLoads(stock);
            noCouponApplied(stock);
            String orderCode = uniqueOrderCodeAssigned();
            saveAssignsId();
            walletDebits(orderCode);
            AccountCredential credential = credentialOf(stock);
            given(accountInventoryService.availableCount(STOCK_SERVICE_ID)).willReturn(1L);
            given(accountInventoryService.takeReservedForOrder(STOCK_SERVICE_ID, CHECKOUT_ID, USER_ID))
                    .willReturn(credential);

            // when
            OrderResponse response = orderService.createForCheckout(USER_ID, createRequest(stock), CHECKOUT_ID);

            // then
            assertThat(response.status()).isEqualTo(OrderStatus.COMPLETED);
            verify(accountInventoryService).takeReservedForOrder(STOCK_SERVICE_ID, CHECKOUT_ID, USER_ID);
            verify(accountInventoryService, never()).takeAvailableForOrder(any());
        }

        @Test
        @DisplayName("idempotencyKey đã tồn tại → trả về order cũ, KHÔNG trừ tiền lần 2")
        void create_withExistingIdempotencyKey_returnsExistingOrder_withoutSecondDebit() {
            // given — order cũ đã tạo trước đó với cùng idempotencyKey
            String key = "idem-" + suffix();
            OrderRecord existing = new OrderRecord("OD" + suffix().toUpperCase(), user, service, PRICE, null, key);
            ReflectionTestUtils.setField(existing, "id", 200L);
            given(orderRepository.findByUser_IdAndIdempotencyKey(USER_ID, key)).willReturn(Optional.of(existing));

            // when — "gửi lại" request y hệt (retry mạng...)
            OrderResponse response = orderService.create(USER_ID, createRequest(service, key));

            // then — trả đúng order cũ
            assertThat(response.orderCode()).isEqualTo(existing.getOrderCode());
            assertThat(response.idempotencyKey()).isEqualTo(key);

            // then — không trừ ví, không load user/service lần nữa (return sớm trước đó)
            verify(walletLedgerService, never()).debit(any(), any(), any(), any(), any(), any(), any());
            verify(userAccountRepository, never()).findByIdForUpdate(any());
            verify(serviceItemRepository, never()).findByPublicId(any());
        }

        @Test
        @DisplayName("idempotencyKey chỉ toàn khoảng trắng → coi như không có, tạo order mới")
        void create_withBlankIdempotencyKey_ignoresIdempotency_andCreatesNewOrder() {
            // given
            userLoads();
            serviceLoads(service);
            noCouponApplied(service);
            String orderCode = uniqueOrderCodeAssigned();
            saveAssignsId();
            walletDebits(orderCode);
            supportTicketCreated();

            // when
            OrderResponse response = orderService.create(USER_ID, createRequest(service, "   "));

            // then
            assertThat(response.status()).isEqualTo(OrderStatus.PROCESSING);
            assertThat(response.orderCode()).isEqualTo(orderCode);
            verify(orderRepository, never()).findByUser_IdAndIdempotencyKey(any(), any());
        }

        @Test
        @DisplayName("thiếu số dư → CONFLICT 'Insufficient wallet balance', không trừ ví, rollback coupon đã claim")
        void create_withInsufficientBalance_conflicts_withoutDebit_andRollsBackCoupon() {
            // given — ví chỉ còn 50đ, giá đơn 100.000đ
            user = UserAccountBuilder.aUser().withId(USER_ID).withBalance(50).build();
            userLoads();
            serviceLoads(service);
            AppliedCoupon appliedCoupon = new AppliedCoupon(null, PRICE, BigDecimal.ZERO.setScale(2), PRICE);
            given(couponService.applyForPurchase(user, service, PRICE, null)).willReturn(appliedCoupon);

            // when/then
            assertThatThrownBy(() -> orderService.create(USER_ID, createRequest(service)))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
                    .hasMessageContaining("Insufficient wallet balance");

            // then — không trừ tiền, không tạo order (tx sẽ rollback toàn bộ)
            verify(walletLedgerService, never()).debit(any(), any(), any(), any(), any(), any(), any());
            verify(orderRepository, never()).save(any(OrderRecord.class));
            verify(couponService).rollbackPreClaim(USER_ID, appliedCoupon);
        }

        @Test
        @DisplayName("user không tồn tại → 404, không chạm tới service/ví")
        void create_withUnknownUser_returns404() {
            // given
            given(userAccountRepository.findByIdForUpdate(USER_ID)).willReturn(Optional.empty());

            // when/then
            assertThatThrownBy(() -> orderService.create(USER_ID, createRequest(service)))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND))
                    .hasMessageContaining("User not found");

            verify(serviceItemRepository, never()).findByPublicId(any());
            verify(walletLedgerService, never()).debit(any(), any(), any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("user bị KHOÁ (không ACTIVE) → 403, không cho mua")
        void create_withLockedUser_returns403() {
            // given
            user.setStatus(UserStatus.LOCKED);
            userLoads();

            // when/then
            assertThatThrownBy(() -> orderService.create(USER_ID, createRequest(service)))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN))
                    .hasMessageContaining("User is not active");

            verify(serviceItemRepository, never()).findByPublicId(any());
            verify(walletLedgerService, never()).debit(any(), any(), any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("service không tồn tại → 404")
        void create_withUnknownService_returns404() {
            // given
            userLoads();
            given(serviceItemRepository.findByPublicId(service.getPublicId())).willReturn(Optional.empty());

            // when/then
            assertThatThrownBy(() -> orderService.create(USER_ID, createRequest(service)))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND))
                    .hasMessageContaining("Service not found");

            verify(walletLedgerService, never()).debit(any(), any(), any(), any(), any(), any(), any());
        }

        @ParameterizedTest(name = "[{index}] {0} → chặn mua")
        @MethodSource("com.example.KendyDigital.service.order.OrderServiceImplTest#unpurchasableServices")
        @DisplayName("service không mua được (status/kho/CTA/giá) → chặn với status đúng")
        void create_withUnpurchasableService_rejects(String label, Consumer<ServiceItem> mutator,
                HttpStatus expectedStatus, String messagePart) {
            // given
            mutator.accept(service);
            userLoads();
            serviceLoads(service);

            // when/then
            assertThatThrownBy(() -> orderService.create(USER_ID, createRequest(service)))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(expectedStatus))
                    .hasMessageContaining(messagePart);

            // then — chưa trừ tiền, chưa tạo order
            verify(walletLedgerService, never()).debit(any(), any(), any(), any(), any(), any(), any());
            verify(orderRepository, never()).save(any(OrderRecord.class));
        }
    }

    @Nested
    @DisplayName(" khuỷu tra cứu (list / search / get) ")
    class Query {

        @Test
        @DisplayName("listByUser không lọc → trả toàn bộ order của user, map đúng sang response")
        void listByUser_withoutFilter_returnsAllOrdersMapped() {
            // given
            OrderRecord first = orderOf(user, service, OrderStatus.PROCESSING);
            OrderRecord second = orderOf(user, service, OrderStatus.COMPLETED);
            given(orderRepository.findAllByUser_IdOrderByCreatedAtDesc(USER_ID, PageRequest.of(0, 50)))
                    .willReturn(List.of(first, second));

            // when
            List<OrderResponse> responses = orderService.listByUser(USER_ID, null);

            // then
            assertThat(responses).extracting(OrderResponse::orderCode)
                    .containsExactly(first.getOrderCode(), second.getOrderCode());
        }

        @Test
        @DisplayName("listByUser có lọc status → query đúng status")
        void listByUser_withStatusFilter_queriesByStatus() {
            // given
            OrderRecord order = orderOf(user, service, OrderStatus.PROCESSING);
            given(orderRepository.findAllByUser_IdAndStatusOrderByCreatedAtDesc(
                    USER_ID, OrderStatus.PROCESSING, PageRequest.of(0, 50)))
                    .willReturn(List.of(order));

            // when
            List<OrderResponse> responses = orderService.listByUser(USER_ID, OrderStatus.PROCESSING);

            // then
            assertThat(responses).hasSize(1);
            assertThat(responses.get(0).status()).isEqualTo(OrderStatus.PROCESSING);
        }

        @Test
        @DisplayName("listByUser phân trang âm/quá lớn → chuẩn hoá về (0, 200)")
        void listByUser_clampsPagination() {
            // given
            given(orderRepository.findAllByUser_IdOrderByCreatedAtDesc(USER_ID, PageRequest.of(0, 200)))
                    .willReturn(List.of());

            // when
            List<OrderResponse> responses = orderService.listByUser(USER_ID, null, -5, 10_000);

            // then
            assertThat(responses).isEmpty();
        }

        @Test
        @DisplayName("searchForUser → chạy qua specification, trả nội dung page")
        void searchForUser_returnsPageContent() {
            // given
            OrderRecord order = orderOf(user, service, OrderStatus.PROCESSING);
            given(orderRepository.findAll(any(Specification.class), eq(PageRequest.of(0, 20))))
                    .willReturn(new PageImpl<>(List.of(order)));

            // when
            List<OrderResponse> responses = orderService.searchForUser(USER_ID, "  netflix  ",
                    OrderStatus.PROCESSING, 0, 20);

            // then
            assertThat(responses).hasSize(1);
            assertThat(responses.get(0).orderCode()).isEqualTo(order.getOrderCode());
        }

        @Test
        @DisplayName("getByCodeForUser → trả order của chính mình")
        void getByCodeForUser_returnsOwnOrder() {
            // given
            OrderRecord order = orderOf(user, service, OrderStatus.PROCESSING);
            given(orderRepository.findByOrderCode(order.getOrderCode())).willReturn(Optional.of(order));

            // when
            OrderResponse response = orderService.getByCodeForUser(USER_ID, order.getOrderCode());

            // then
            assertThat(response.orderCode()).isEqualTo(order.getOrderCode());
            assertThat(response.userId()).isEqualTo(user.getPublicId());
        }

        @Test
        @DisplayName("IDOR: order của user khác → 404 (chống dò orderCode, không lộ 403)")
        void getByCodeForUser_otherUsersOrder_returns404() {
            // given — order thuộc về user khác
            UserAccount otherUser = UserAccountBuilder.aUser().withId(OTHER_USER_ID).build();
            OrderRecord order = orderOf(otherUser, service, OrderStatus.PROCESSING);
            given(orderRepository.findByOrderCode(order.getOrderCode())).willReturn(Optional.of(order));

            // when/then
            assertThatThrownBy(() -> orderService.getByCodeForUser(USER_ID, order.getOrderCode()))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND))
                    .hasMessageContaining("Order not found");
        }

        @Test
        @DisplayName("getByCodeForUser mã không tồn tại → 404")
        void getByCodeForUser_unknownCode_returns404() {
            // given
            given(orderRepository.findByOrderCode("ODNOTEXIST")).willReturn(Optional.empty());

            // when/then
            assertThatThrownBy(() -> orderService.getByCodeForUser(USER_ID, "ODNOTEXIST"))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND))
                    .hasMessageContaining("Order not found");
        }

        @Test
        @DisplayName("getByCodeForAdmin → admin xem được order của user khác (không kiểm tra chủ đơn)")
        void getByCodeForAdmin_returnsAnyOrder() {
            // given
            UserAccount otherUser = UserAccountBuilder.aUser().withId(OTHER_USER_ID).build();
            OrderRecord order = orderOf(otherUser, service, OrderStatus.PROCESSING);
            given(orderRepository.findByOrderCode(order.getOrderCode())).willReturn(Optional.of(order));

            // when
            OrderResponse response = orderService.getByCodeForAdmin(order.getOrderCode());

            // then
            assertThat(response.userId()).isEqualTo(otherUser.getPublicId());
        }

        @Test
        @DisplayName("listForAdmin → đổi publicId user thành id nội bộ, lọc theo status")
        void listForAdmin_resolvesPublicUserId_andFiltersByStatus() {
            // given
            UserAccount otherUser = UserAccountBuilder.aUser().withId(OTHER_USER_ID).build();
            OrderRecord order = orderOf(otherUser, service, OrderStatus.PROCESSING);
            given(userAccountRepository.findByPublicId(otherUser.getPublicId())).willReturn(Optional.of(otherUser));
            given(orderRepository.findAllByUser_IdAndStatusOrderByCreatedAtDesc(
                    OTHER_USER_ID, OrderStatus.PROCESSING, PageRequest.of(0, 50)))
                    .willReturn(List.of(order));

            // when
            List<OrderResponse> responses = orderService.listForAdmin(OrderStatus.PROCESSING, otherUser.getPublicId());

            // then
            assertThat(responses).hasSize(1);
            assertThat(responses.get(0).userId()).isEqualTo(otherUser.getPublicId());
        }

        @Test
        @DisplayName("listForAdmin có limit → giới hạn page size, không lọc gì thêm")
        void listForAdmin_withLimit_limitsPageSize() {
            // given
            given(orderRepository.findAllByOrderByCreatedAtDesc(PageRequest.of(0, 10))).willReturn(List.of());

            // when
            List<OrderResponse> responses = orderService.listForAdmin(null, null, 10);

            // then
            assertThat(responses).isEmpty();
        }

        @Test
        @DisplayName("searchForAdmin → chạy qua specification với limit")
        void searchForAdmin_usesSpecification_andLimit() {
            // given
            OrderRecord order = orderOf(user, service, OrderStatus.PROCESSING);
            given(orderRepository.findAll(any(Specification.class), eq(PageRequest.of(0, 10))))
                    .willReturn(new PageImpl<>(List.of(order)));

            // when
            List<OrderResponse> responses = orderService.searchForAdmin("netflix", OrderStatus.PROCESSING, null, 10);

            // then
            assertThat(responses).hasSize(1);
            assertThat(responses.get(0).orderCode()).isEqualTo(order.getOrderCode());
        }
    }

    @Nested
    @DisplayName(" khuỷu huỷ & hoàn tiền phía user (cancelForUser) ")
    class CancelForUser {

        @Test
        @DisplayName("huỷ đơn PROCESSING của mình → hoàn tiền vào ví (credit type REFUND) + status CANCELLED")
        void cancelForUser_cancelsOwnProcessingOrder_andRefundsWallet() {
            // given
            OrderRecord order = orderOf(user, service, OrderStatus.PROCESSING);
            given(orderRepository.findByOrderCodeForUpdate(order.getOrderCode())).willReturn(Optional.of(order));
            given(walletLedgerService.credit(any(), any(), any(), any(), any(), any(), any())).willReturn(refundTx());
            String reason = "Đổi ý không dùng nữa";

            // when
            OrderResponse response = orderService.cancelForUser(USER_ID, order.getOrderCode(),
                    new CancelOrderRequest(reason));

            // then — status CANCELLED, lý do ghi vào userNote
            assertThat(response.status()).isEqualTo(OrderStatus.CANCELLED);
            assertThat(response.userNote()).isEqualTo(reason);

            // then — hoàn tiền ĐÚNG tham số: type REFUND, đủ số tiền đơn, createdBy = null (user tự huỷ)
            verify(walletLedgerService).credit(USER_ID, PRICE, WalletTransactionType.REFUND, "ORDER",
                    ORDER_ID, "Cancel order " + order.getOrderCode(), null);
            assertThat(order.getRefundTransaction()).isNotNull();
            assertThat(order.getRefundTransaction().getId()).isEqualTo(REFUND_TX_ID);

            // then — thu hồi entitlement + event + audit + thông báo
            verify(entitlementService).revokeForOrder(same(order), eq(reason));
            verify(orderEventRepository).save(argThat(event ->
                    event.getFromStatus() == OrderStatus.PROCESSING
                            && event.getToStatus() == OrderStatus.CANCELLED
                            && USER_ID.equals(event.getActorUserId())
                            && "USER".equals(event.getActorRole())
                            && reason.equals(event.getNote())));
            verify(auditService).recordSystem(eq("ORDER_CANCELLED_BY_USER"), eq("ORDER"), eq(ORDER_ID),
                    contains("refundTransactionId=" + REFUND_TX_ID));
            verify(userNotificationService).createLocalized(eq(USER_ID),
                    eq("notification.order.cancelled.title"),
                    eq("notification.order.cancelled.body"),
                    isNull(), any(), eq("ORDER"), contains("/orders/"));
        }

        @Test
        @DisplayName("IDOR: huỷ order của user khác → 404 và KHÔNG hoàn tiền vào ví ai cả")
        void cancelForUser_otherUsersOrder_returns404_withoutRefund() {
            // given
            UserAccount otherUser = UserAccountBuilder.aUser().withId(OTHER_USER_ID).build();
            OrderRecord order = orderOf(otherUser, service, OrderStatus.PROCESSING);
            given(orderRepository.findByOrderCodeForUpdate(order.getOrderCode())).willReturn(Optional.of(order));

            // when/then
            assertThatThrownBy(() -> orderService.cancelForUser(USER_ID, order.getOrderCode(),
                    new CancelOrderRequest("thử huỷ đơn người khác")))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND))
                    .hasMessageContaining("Order not found");

            verify(walletLedgerService, never()).credit(any(), any(), any(), any(), any(), any(), any());
            verify(entitlementService, never()).revokeForOrder(any(), any());
        }

        @Test
        @DisplayName("mã order không tồn tại → 404")
        void cancelForUser_unknownOrderCode_returns404() {
            // given
            given(orderRepository.findByOrderCodeForUpdate("ODNOTEXIST")).willReturn(Optional.empty());

            // when/then
            assertThatThrownBy(() -> orderService.cancelForUser(USER_ID, "ODNOTEXIST",
                    new CancelOrderRequest("huỷ thử")))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND))
                    .hasMessageContaining("Order not found");

            verify(walletLedgerService, never()).credit(any(), any(), any(), any(), any(), any(), any());
        }

        @ParameterizedTest(name = "[{index}] status = {0} → không còn huỷ được")
        @EnumSource(value = OrderStatus.class, names = {
                "PAID", "DELIVERED", "COMPLETED", "WARRANTY", "CANCELLED", "FAILED", "REFUNDED"})
        @DisplayName("guard: status đã qua giai đoạn huỷ → CONFLICT, không hoàn tiền")
        void cancelForUser_nonCancellableStatus_conflicts(OrderStatus status) {
            // given
            OrderRecord order = orderOf(user, service, status);
            given(orderRepository.findByOrderCodeForUpdate(order.getOrderCode())).willReturn(Optional.of(order));

            // when/then
            assertThatThrownBy(() -> orderService.cancelForUser(USER_ID, order.getOrderCode(),
                    new CancelOrderRequest("huỷ thử")))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
                    .hasMessageContaining("Order cannot be cancelled");

            verify(walletLedgerService, never()).credit(any(), any(), any(), any(), any(), any(), any());
        }

        @ParameterizedTest(name = "[{index}] status = {0} → được huỷ")
        @EnumSource(value = OrderStatus.class, names = {"PENDING_PAYMENT", "PROCESSING"})
        @DisplayName("chỉ PENDING_PAYMENT / PROCESSING còn huỷ được (có hoàn tiền)")
        void cancelForUser_activeStatuses_areCancellable(OrderStatus status) {
            // given
            OrderRecord order = orderOf(user, service, status);
            given(orderRepository.findByOrderCodeForUpdate(order.getOrderCode())).willReturn(Optional.of(order));
            given(walletLedgerService.credit(any(), any(), any(), any(), any(), any(), any())).willReturn(refundTx());

            // when
            OrderResponse response = orderService.cancelForUser(USER_ID, order.getOrderCode(),
                    new CancelOrderRequest("huỷ vì đổi ý"));

            // then
            assertThat(response.status()).isEqualTo(OrderStatus.CANCELLED);
            verify(walletLedgerService).credit(any(), any(), eq(WalletTransactionType.REFUND),
                    any(), any(), any(), any());
        }
    }

    @Nested
    @DisplayName(" khuỷu admin vận hành (complete / fail / refund / huỷ / ghi chú / ...) ")
    class AdminOperations {

        @Test
        @DisplayName("complete đơn PROCESSING → COMPLETED, kích hoạt entitlement, ghi event + audit + thông báo")
        void complete_processingOrder_completes_andActivatesEntitlement() {
            // given
            OrderRecord order = orderOf(user, service, OrderStatus.PROCESSING);
            given(orderRepository.findByOrderCodeForUpdate(order.getOrderCode())).willReturn(Optional.of(order));

            // when
            OrderResponse response = orderService.complete(order.getOrderCode(), ADMIN_ID,
                    new AdminOrderUpdateRequest("{\"login\":\"ok\"}", "Đã xử lý xong"));

            // then
            assertThat(response.status()).isEqualTo(OrderStatus.COMPLETED);
            assertThat(response.resultData()).isEqualTo("{\"login\":\"ok\"}");
            assertThat(response.adminNote()).isEqualTo("Đã xử lý xong");
            verify(entitlementService).activateForOrder(same(order));
            verify(orderEventRepository).save(argThat(event ->
                    event.getToStatus() == OrderStatus.COMPLETED
                            && "ADMIN".equals(event.getActorRole())
                            && ADMIN_ID.equals(event.getActorUserId())));
            verify(auditService).recordAdmin(eq(ADMIN_ID), eq("ORDER_COMPLETED"), eq("ORDER"), eq(ORDER_ID),
                    contains("adminNote=Đã xử lý xong"));
            verify(userNotificationService).createLocalized(eq(USER_ID),
                    eq("notification.order.completed.title"), eq("notification.order.completed.body"),
                    isNull(), any(), eq("ORDER"), contains("/orders/"));
        }

        @Test
        @DisplayName("fail đơn PROCESSING → FAILED, thu hồi entitlement")
        void fail_processingOrder_marksFailed_andRevokesEntitlement() {
            // given
            OrderRecord order = orderOf(user, service, OrderStatus.PROCESSING);
            given(orderRepository.findByOrderCodeForUpdate(order.getOrderCode())).willReturn(Optional.of(order));

            // when
            OrderResponse response = orderService.fail(order.getOrderCode(), ADMIN_ID,
                    new AdminOrderUpdateRequest(null, "Lỗi từ nhà cung cấp"));

            // then
            assertThat(response.status()).isEqualTo(OrderStatus.FAILED);
            assertThat(response.adminNote()).isEqualTo("Lỗi từ nhà cung cấp");
            verify(entitlementService).revokeForOrder(same(order), eq("Lỗi từ nhà cung cấp"));
            verify(auditService).recordAdmin(eq(ADMIN_ID), eq("ORDER_FAILED"), eq("ORDER"), eq(ORDER_ID),
                    contains("adminNote=Lỗi từ nhà cung cấp"));
            verify(walletLedgerService, never()).credit(any(), any(), any(), any(), any(), any(), any());
        }

        @ParameterizedTest(name = "[{index}] status = {0} → không complete được")
        @EnumSource(value = OrderStatus.class, names = {"COMPLETED", "CANCELLED", "REFUNDED", "FAILED"})
        @DisplayName("guard complete: status kết thúc → CONFLICT, không kích hoạt entitlement")
        void complete_terminalStatus_conflicts(OrderStatus status) {
            // given
            OrderRecord order = orderOf(user, service, status);
            given(orderRepository.findByOrderCodeForUpdate(order.getOrderCode())).willReturn(Optional.of(order));

            // when/then
            assertThatThrownBy(() -> orderService.complete(order.getOrderCode(), ADMIN_ID,
                    new AdminOrderUpdateRequest(null, null)))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
                    .hasMessageContaining("Order cannot be completed");

            verify(entitlementService, never()).activateForOrder(any());
        }

        @ParameterizedTest(name = "[{index}] status = {0} → không fail được")
        @EnumSource(value = OrderStatus.class, names = {"COMPLETED", "CANCELLED", "REFUNDED", "FAILED"})
        @DisplayName("guard fail: status kết thúc → CONFLICT, không thu hồi entitlement")
        void fail_terminalStatus_conflicts(OrderStatus status) {
            // given
            OrderRecord order = orderOf(user, service, status);
            given(orderRepository.findByOrderCodeForUpdate(order.getOrderCode())).willReturn(Optional.of(order));

            // when/then
            assertThatThrownBy(() -> orderService.fail(order.getOrderCode(), ADMIN_ID,
                    new AdminOrderUpdateRequest(null, null)))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
                    .hasMessageContaining("Order cannot be failed");

            verify(entitlementService, never()).revokeForOrder(any(), any());
        }

        @Test
        @DisplayName("cancelByAdmin → hoàn tiền vào ví với createdBy = admin, status CANCELLED, note ghi nhận admin")
        void cancelByAdmin_cancels_andRefundsAsAdmin() {
            // given
            OrderRecord order = orderOf(user, service, OrderStatus.PROCESSING);
            given(orderRepository.findByOrderCodeForUpdate(order.getOrderCode())).willReturn(Optional.of(order));
            given(walletLedgerService.credit(any(), any(), any(), any(), any(), any(), any())).willReturn(refundTx());
            String reason = "Đơn vi phạm điều khoản";

            // when
            OrderResponse response = orderService.cancelByAdmin(order.getOrderCode(), ADMIN_ID,
                    new CancelOrderRequest(reason));

            // then
            assertThat(response.status()).isEqualTo(OrderStatus.CANCELLED);
            assertThat(response.adminNote()).isEqualTo(reason);
            verify(walletLedgerService).credit(USER_ID, PRICE, WalletTransactionType.REFUND, "ORDER",
                    ORDER_ID, "Admin cancel order " + order.getOrderCode(), ADMIN_ID);
            verify(auditService).recordAdmin(eq(ADMIN_ID), eq("ORDER_CANCELLED_BY_ADMIN"), eq("ORDER"),
                    eq(ORDER_ID), contains("reason=" + reason));
        }

        @Test
        @DisplayName("refund đơn PROCESSING → cộng lại ví (credit type REFUND), status REFUNDED, createdBy = admin")
        void refund_processingOrder_creditsWallet_andMarksRefunded() {
            // given
            OrderRecord order = orderOf(user, service, OrderStatus.PROCESSING);
            given(orderRepository.findByOrderCodeForUpdate(order.getOrderCode())).willReturn(Optional.of(order));
            given(walletLedgerService.credit(any(), any(), any(), any(), any(), any(), any())).willReturn(refundTx());
            String reason = "Khách yêu cầu hoàn tiền";

            // when
            OrderResponse response = orderService.refund(order.getOrderCode(), ADMIN_ID, new RefundOrderRequest(reason));

            // then — status REFUNDED và refund transaction gắn vào order
            assertThat(response.status()).isEqualTo(OrderStatus.REFUNDED);
            assertThat(order.getRefundTransaction()).isNotNull();
            assertThat(order.getRefundTransaction().getId()).isEqualTo(REFUND_TX_ID);

            // then — cộng tiền đúng tham số: type REFUND, đủ số tiền đơn, createdBy = admin
            verify(walletLedgerService).credit(USER_ID, PRICE, WalletTransactionType.REFUND, "ORDER",
                    ORDER_ID, "Refund order " + order.getOrderCode(), ADMIN_ID);
            verify(entitlementService).revokeForOrder(same(order), eq(reason));
            verify(auditService).recordAdmin(eq(ADMIN_ID), eq("ORDER_REFUNDED"), eq("ORDER"), eq(ORDER_ID),
                    contains("reason=" + reason));
            verify(userNotificationService).createLocalized(eq(USER_ID),
                    eq("notification.order.refunded.title"), eq("notification.order.refunded.body"),
                    isNull(), any(), eq("ORDER"), contains("/orders/"));
        }

        @Test
        @DisplayName("guard refund: đơn đã REFUNDED → hoàn lần 2 bị chặn, KHÔNG cộng tiền lần nữa")
        void refund_alreadyRefunded_conflicts_withoutSecondCredit() {
            // given — đơn đã hoàn tiền trước đó
            OrderRecord order = orderOf(user, service, OrderStatus.PROCESSING);
            order.refund(refundTx(), "hoàn lần đầu");
            given(orderRepository.findByOrderCodeForUpdate(order.getOrderCode())).willReturn(Optional.of(order));

            // when/then
            assertThatThrownBy(() -> orderService.refund(order.getOrderCode(), ADMIN_ID,
                    new RefundOrderRequest("hoàn lần nữa")))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
                    .hasMessageContaining("already been refunded");

            verify(walletLedgerService, never()).credit(any(), any(), any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("guard refund: đơn CANCELLED → 'đã được xử lý xong', không refund qua đường này")
        void refund_cancelledOrder_conflicts() {
            // given
            OrderRecord order = orderOf(user, service, OrderStatus.PROCESSING);
            order.cancelByUser("khách tự huỷ trước đó", null);
            given(orderRepository.findByOrderCodeForUpdate(order.getOrderCode())).willReturn(Optional.of(order));

            // when/then
            assertThatThrownBy(() -> orderService.refund(order.getOrderCode(), ADMIN_ID,
                    new RefundOrderRequest("cố hoàn thêm")))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
                    .hasMessageContaining("Cancelled order has already been handled");

            verify(walletLedgerService, never()).credit(any(), any(), any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("refund đơn đã giao credential → credential chuyển sang REFUNDED, audit riêng")
        void refund_orderWithDeliveredCredential_marksCredentialRefunded() {
            // given — đơn ACCOUNT_STOCK đã giao tài khoản
            ServiceItem stock = stockService();
            OrderRecord order = orderOf(user, stock, OrderStatus.COMPLETED);
            AccountCredential credential = credentialOf(stock);
            credential.deliver(order, user);
            order.attachDeliveredCredential(credential);
            given(orderRepository.findByOrderCodeForUpdate(order.getOrderCode())).willReturn(Optional.of(order));
            given(walletLedgerService.credit(any(), any(), any(), any(), any(), any(), any())).willReturn(refundTx());

            // when
            OrderResponse response = orderService.refund(order.getOrderCode(), ADMIN_ID,
                    new RefundOrderRequest("tài khoản lỗi ngay từ đầu"));

            // then — vừa refund order vừa thu hồi credential
            assertThat(response.status()).isEqualTo(OrderStatus.REFUNDED);
            assertThat(credential.getStatus()).isEqualTo(AccountCredentialStatus.REFUNDED);
            verify(auditService).recordAdmin(eq(ADMIN_ID), eq("ACCOUNT_CREDENTIAL_REFUNDED"),
                    eq("ACCOUNT_CREDENTIAL"), any(), anyString());
            verify(auditService).recordAdmin(eq(ADMIN_ID), eq("ORDER_REFUNDED"), eq("ORDER"), eq(ORDER_ID),
                    anyString());
        }

        @Test
        @DisplayName("refund mã order không tồn tại → 404, không cộng tiền")
        void refund_unknownOrder_returns404() {
            // given
            given(orderRepository.findByOrderCodeForUpdate("ODNOTEXIST")).willReturn(Optional.empty());

            // when/then
            assertThatThrownBy(() -> orderService.refund("ODNOTEXIST", ADMIN_ID, new RefundOrderRequest("hoàn thử")))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND))
                    .hasMessageContaining("Order not found");

            verify(walletLedgerService, never()).credit(any(), any(), any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("bulkRefund → hoàn TỪNG đơn một, cả hai đều REFUNDED, cộng tiền 2 lần")
        void bulkRefund_refundsEachOrderOnce() {
            // given — 2 đơn (1 PROCESSING, 1 COMPLETED) đều đủ điều kiện hoàn
            OrderRecord first = orderOf(user, service, OrderStatus.PROCESSING, 101L);
            OrderRecord second = orderOf(user, service, OrderStatus.COMPLETED, 102L);
            given(orderRepository.findByOrderCodeForUpdate(first.getOrderCode())).willReturn(Optional.of(first));
            given(orderRepository.findByOrderCodeForUpdate(second.getOrderCode())).willReturn(Optional.of(second));
            given(walletLedgerService.credit(any(), any(), any(), any(), any(), any(), any())).willReturn(refundTx());

            // when
            List<OrderResponse> responses = orderService.bulkRefund(ADMIN_ID,
                    new BulkRefundOrdersRequest(List.of(first.getOrderCode(), second.getOrderCode()), "sự cố hệ thống"));

            // then
            assertThat(responses).hasSize(2);
            assertThat(responses).allSatisfy(r -> assertThat(r.status()).isEqualTo(OrderStatus.REFUNDED));
            verify(walletLedgerService, times(2)).credit(any(), any(), eq(WalletTransactionType.REFUND),
                    eq("ORDER"), any(), anyString(), eq(ADMIN_ID));
        }

        @Test
        @DisplayName("updateAdminNote → ghi note vào order và audit")
        void updateAdminNote_writesNote_andAudits() {
            // given
            OrderRecord order = orderOf(user, service, OrderStatus.PROCESSING);
            given(orderRepository.findByOrderCodeForUpdate(order.getOrderCode())).willReturn(Optional.of(order));

            // when
            OrderResponse response = orderService.updateAdminNote(order.getOrderCode(), ADMIN_ID,
                    new OrderNoteRequest("Ưu tiên xử lý trong hôm nay"));

            // then
            assertThat(response.adminNote()).isEqualTo("Ưu tiên xử lý trong hôm nay");
            verify(auditService).recordAdmin(ADMIN_ID, "ORDER_ADMIN_NOTE_UPDATED", "ORDER", ORDER_ID,
                    "Ưu tiên xử lý trong hôm nay");
        }

        @Test
        @DisplayName("updateUserNote → ghi note cho user và audit")
        void updateUserNote_writesNote_andAudits() {
            // given
            OrderRecord order = orderOf(user, service, OrderStatus.PROCESSING);
            given(orderRepository.findByOrderCodeForUpdate(order.getOrderCode())).willReturn(Optional.of(order));

            // when
            OrderResponse response = orderService.updateUserNote(order.getOrderCode(), ADMIN_ID,
                    new OrderNoteRequest("Khách cung cấp thêm thông tin đăng nhập"));

            // then
            assertThat(response.userNote()).isEqualTo("Khách cung cấp thêm thông tin đăng nhập");
            verify(auditService).recordAdmin(ADMIN_ID, "ORDER_USER_NOTE_UPDATED", "ORDER", ORDER_ID,
                    "Khách cung cấp thêm thông tin đăng nhập");
        }

        @Test
        @DisplayName("extend đơn PROCESSING (chưa có deadline) → đặt deadline = hiện tại + số phút")
        void extend_processingOrder_extendsDeadlineFromNow() {
            // given
            OrderRecord order = orderOf(user, service, OrderStatus.PROCESSING);
            given(orderRepository.findByOrderCodeForUpdate(order.getOrderCode())).willReturn(Optional.of(order));

            // when
            OrderResponse response = orderService.extend(order.getOrderCode(), ADMIN_ID,
                    new ExtendOrderRequest(120, "chờ khách bổ sung thông tin"));

            // then
            assertThat(response.processingDeadlineAt()).isAfter(Instant.now());
            verify(auditService).recordAdmin(eq(ADMIN_ID), eq("ORDER_EXTENDED"), eq("ORDER"), eq(ORDER_ID),
                    contains("minutes=120"));
        }

        @Test
        @DisplayName("extend khi còn deadline cũ → cộng dồn trên deadline cũ (không tính lại từ đầu)")
        void extend_existingDeadline_stacksOnTopOfOldDeadline() {
            // given — deadline cũ còn 1 giờ nữa mới hết
            OrderRecord order = orderOf(user, service, OrderStatus.PROCESSING);
            Instant oldDeadline = Instant.now().plusSeconds(3600);
            ReflectionTestUtils.setField(order, "processingDeadlineAt", oldDeadline);
            given(orderRepository.findByOrderCodeForUpdate(order.getOrderCode())).willReturn(Optional.of(order));

            // when
            OrderResponse response = orderService.extend(order.getOrderCode(), ADMIN_ID,
                    new ExtendOrderRequest(30, "gia hạn thêm"));

            // then — deadline mới = deadline cũ + 30 phút
            assertThat(response.processingDeadlineAt()).isAfter(oldDeadline.plusSeconds(29 * 60));
        }

        @Test
        @DisplayName("guard extend: đơn COMPLETED → CONFLICT (chỉ pending/processing được gia hạn)")
        void extend_completedOrder_conflicts() {
            // given
            OrderRecord order = orderOf(user, service, OrderStatus.COMPLETED);
            given(orderRepository.findByOrderCodeForUpdate(order.getOrderCode())).willReturn(Optional.of(order));

            // when/then
            assertThatThrownBy(() -> orderService.extend(order.getOrderCode(), ADMIN_ID,
                    new ExtendOrderRequest(30, "gia hạn")))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
                    .hasMessageContaining("Only pending/processing orders can be extended");
        }

        @Test
        @DisplayName("reprocess đơn FAILED → về lại PROCESSING, ghi event + audit")
        void reprocess_failedOrder_backToProcessing() {
            // given
            OrderRecord order = orderOf(user, service, OrderStatus.FAILED);
            given(orderRepository.findByOrderCodeForUpdate(order.getOrderCode())).willReturn(Optional.of(order));

            // when
            OrderResponse response = orderService.reprocess(order.getOrderCode(), ADMIN_ID,
                    new ReprocessOrderRequest("nhà cung cấp đã xử lý lại"));

            // then
            assertThat(response.status()).isEqualTo(OrderStatus.PROCESSING);
            verify(orderEventRepository).save(argThat(event ->
                    event.getToStatus() == OrderStatus.PROCESSING
                            && "ADMIN".equals(event.getActorRole())));
            verify(auditService).recordAdmin(eq(ADMIN_ID), eq("ORDER_REPROCESSED"), eq("ORDER"), eq(ORDER_ID),
                    anyString());
        }

        @Test
        @DisplayName("guard reprocess: đơn REFUNDED → CONFLICT (tiền đã về ví, không xử lý lại)")
        void reprocess_refundedOrder_conflicts() {
            // given
            OrderRecord order = orderOf(user, service, OrderStatus.PROCESSING);
            order.refund(refundTx(), "đã hoàn tiền");
            given(orderRepository.findByOrderCodeForUpdate(order.getOrderCode())).willReturn(Optional.of(order));

            // when/then
            assertThatThrownBy(() -> orderService.reprocess(order.getOrderCode(), ADMIN_ID,
                    new ReprocessOrderRequest("thử xử lý lại")))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
                    .hasMessageContaining("Refunded order cannot be reprocessed");
        }

        @Test
        @DisplayName("updateManualWorkflow đơn MANUAL → cập nhật checklist/deadline/note/status và sync tasks với admin hiện tại")
        void updateManualWorkflow_onManualOrder_updatesFields_andSyncsTasks() {
            // given
            OrderRecord order = orderOf(user, service, OrderStatus.PROCESSING);
            given(orderRepository.findByOrderCodeForUpdate(order.getOrderCode())).willReturn(Optional.of(order));
            UserAccount currentAdmin = UserAccountBuilder.aUser().withId(ADMIN_ID).withRole(UserRole.ADMIN).build();
            given(userAccountRepository.findById(ADMIN_ID)).willReturn(Optional.of(currentAdmin));
            Instant deadline = Instant.now().plusSeconds(1800);
            ManualOrderWorkflowRequest request = new ManualOrderWorkflowRequest(null, deadline,
                    "1. Kiểm tra tài khoản\n2. Chuyển cho khách", "ghi chú nội bộ",
                    ManualWorkflowStatus.IN_PROGRESS, List.of());

            // when
            OrderResponse response = orderService.updateManualWorkflow(order.getOrderCode(), ADMIN_ID, request);

            // then — các field workflow được cập nhật
            assertThat(response.manualWorkflowStatus()).isEqualTo(ManualWorkflowStatus.IN_PROGRESS);
            assertThat(response.manualChecklist()).isEqualTo("1. Kiểm tra tài khoản\n2. Chuyển cho khách");
            assertThat(response.processingDeadlineAt()).isEqualTo(deadline);
            assertThat(response.adminNote()).isEqualTo("ghi chú nội bộ");

            // then — không gán admin mới → sync tasks với admin đang thao tác
            verify(manualOrderTaskService).syncTasks(same(order), same(currentAdmin), eq(List.of()));
        }

        @Test
        @DisplayName("guard updateManualWorkflow: đơn không phải MANUAL → CONFLICT, không sync tasks")
        void updateManualWorkflow_onNonManualOrder_conflicts() {
            // given — đơn ACCOUNT_STOCK không có workflow thủ công
            OrderRecord order = orderOf(user, stockService(), OrderStatus.PROCESSING);
            given(orderRepository.findByOrderCodeForUpdate(order.getOrderCode())).willReturn(Optional.of(order));

            // when/then
            assertThatThrownBy(() -> orderService.updateManualWorkflow(order.getOrderCode(), ADMIN_ID,
                    new ManualOrderWorkflowRequest(null, null, null, null, null, List.of())))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
                    .hasMessageContaining("Only manual service orders have workflow fields");

            verify(manualOrderTaskService, never()).syncTasks(any(), any(), any());
        }

        @Test
        @DisplayName("updateManualTask → uỷ quyền cho ManualOrderTaskService.updateTaskStatus với đủ tham số")
        void updateManualTask_delegatesToTaskService() {
            // given
            OrderRecord order = orderOf(user, service, OrderStatus.PROCESSING);
            given(orderRepository.findByOrderCodeForUpdate(order.getOrderCode())).willReturn(Optional.of(order));
            UUID taskId = UUID.randomUUID();
            ManualOrderTaskStatusRequest request = new ManualOrderTaskStatusRequest(true);

            // when
            OrderResponse response = orderService.updateManualTask(order.getOrderCode(), ADMIN_ID, taskId, request);

            // then
            assertThat(response.orderCode()).isEqualTo(order.getOrderCode());
            verify(manualOrderTaskService).updateTaskStatus(same(order), eq(ADMIN_ID), eq(taskId), same(request));
        }
    }

}
