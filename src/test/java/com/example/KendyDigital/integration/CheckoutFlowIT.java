package com.example.KendyDigital.integration;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import com.example.KendyDigital.dto.catalog.request.CreateServiceCategoryRequest;
import com.example.KendyDigital.dto.catalog.request.CreateServiceRequest;
import com.example.KendyDigital.dto.inventory.request.CreateAccountCredentialRequest;
import com.example.KendyDigital.model.catalog.ServiceCtaType;
import com.example.KendyDigital.model.catalog.ServiceStatus;
import com.example.KendyDigital.model.catalog.ServiceStockStatus;
import com.example.KendyDigital.model.catalog.ServiceType;
import com.example.KendyDigital.model.deposit.DepositStatus;
import com.example.KendyDigital.model.user.UserAccount;
import com.example.KendyDigital.model.user.UserRole;
import com.example.KendyDigital.model.user.UserStatus;
import com.example.KendyDigital.repository.DepositRequestRepository;
import com.example.KendyDigital.repository.ServiceItemRepository;
import com.example.KendyDigital.repository.UserAccountRepository;
import com.example.KendyDigital.service.catalog.ServiceCatalogService;
import com.example.KendyDigital.service.catalog.ServiceCategoryService;
import com.example.KendyDigital.service.product_inventory.AccountInventoryService;
import com.example.KendyDigital.testsupport.JwtTestUtils;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * IT luồng mua service bằng chuyển khoản ({@code POST /api/checkout/service}) trên hạ tầng
 * {@link AbstractIntegrationIT}, gọi qua HTTP thật (REST Assured + JWT từ login).
 *
 * <p>Seed như {@link OrderRaceConditionIT}: admin tạo category + service ACTIVE + 1 credential;
 * buyer có số dư. Checkout tạo {@code CheckoutSession} ở trạng thái PENDING_PAYMENT kèm
 * {@code DepositRequest} (luồng chuyển khoản: tạo deposit trước, đối soát sau).</p>
 */
@DisplayName("Luồng checkout service: tạo phiên PENDING_PAYMENT + sinh deposit")
class CheckoutFlowIT extends AbstractIntegrationIT {

    private static final String PASSWORD = "password123";
    private static final String SERVICE_PRICE = "100000.00";

    @LocalServerPort
    private int port;

    @Autowired
    private ServiceCategoryService categoryService;
    @Autowired
    private ServiceCatalogService catalogService;
    @Autowired
    private AccountInventoryService inventoryService;
    @Autowired
    private ServiceItemRepository serviceItemRepository;
    @Autowired
    private UserAccountRepository userAccountRepository;
    @Autowired
    private DepositRequestRepository depositRequestRepository;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private PlatformTransactionManager transactionManager;

    private UserAccount buyer;
    private UUID servicePublicId;
    private Long serviceItemId;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> {
            UserAccount adminUser = new UserAccount("admin_" + suffix,
                    "admin_" + suffix + "@checkout-it.test", null, passwordEncoder.encode(PASSWORD));
            adminUser.setRole(UserRole.ADMIN);
            adminUser = userAccountRepository.save(adminUser);

            buyer = new UserAccount("buyer_" + suffix,
                    "buyer_" + suffix + "@checkout-it.test", null, passwordEncoder.encode(PASSWORD));
            buyer.setStatus(UserStatus.ACTIVE);
            buyer.setBalance(BigDecimal.valueOf(1_000_000).setScale(2, RoundingMode.HALF_UP));
            buyer = userAccountRepository.save(buyer);

            var cat = categoryService.create(adminUser.getId(), new CreateServiceCategoryRequest(
                    "Cat " + suffix, "cat-" + suffix, null, 0, null, null, null, null, null, null, null));

            var svcReq = new CreateServiceRequest(
                    "Svc " + suffix, "svc-" + suffix,
                    "Short", "Full",
                    BigDecimal.valueOf(100_000), "100.000đ", BigDecimal.valueOf(50_000),
                    ServiceType.ACCOUNT_STOCK, null, null, ServiceStatus.ACTIVE, ServiceStockStatus.AVAILABLE,
                    ServiceCtaType.BUY_NOW, null, false, true, null,
                    "Req", "Benefits", "Notes", "24h", "7 days",
                    0, cat.id(), null, null,
                    null);
            servicePublicId = catalogService.create(adminUser.getId(), svcReq).id();
            serviceItemId = serviceItemRepository.findByPublicId(servicePublicId).orElseThrow().getId();

            inventoryService.create(adminUser.getId(), servicePublicId, new CreateAccountCredentialRequest(
                    "login_" + suffix, "pass_" + suffix, null, null, null, null, null, null));
        });
    }

    @Test
    @DisplayName("POST /api/checkout/service → PENDING_PAYMENT + sinh deposit; getStatus trả cùng phiên")
    void checkoutService_taoPhienPendingPayment_vaDeposit() {
        // given — buyer đã đăng nhập lấy JWT
        String token = JwtTestUtils.login(port, buyer.getEmail(), PASSWORD);

        // when — gọi checkout qua HTTP thật
        Response response = given().baseUri(base())
                .header("Authorization", JwtTestUtils.bearer(token))
                .contentType(ContentType.JSON)
                .body(Map.of(
                        "serviceId", servicePublicId.toString(),
                        "idempotencyKey", "checkout-it-" + UUID.randomUUID()))
                .when().post("/api/checkout/service")
                .then().statusCode(200)
                .extract().response();

        // then — phiên checkout PENDING_PAYMENT kèm deposit
        String checkoutCode = response.jsonPath().getString("checkoutCode");
        assertThat(checkoutCode).as("Checkout phải trả checkoutCode").isNotBlank();
        assertThat(response.jsonPath().getString("status"))
                .as("Trạng thái ban đầu của checkout chuyển khoản")
                .isEqualTo("PENDING_PAYMENT");
        String depositCode = response.jsonPath().getString("deposit.depositCode");
        assertThat(depositCode).as("Checkout phải sinh deposit để buyer chuyển khoản").isNotBlank();
        assertThat(new BigDecimal(response.jsonPath().getString("amount"))).isEqualByComparingTo(SERVICE_PRICE);

        // then — deposit trong DB ở trạng thái PENDING với đúng số tiền
        var deposit = depositRequestRepository.findByDepositCode(depositCode).orElseThrow();
        assertThat(deposit.getStatus()).isEqualTo(DepositStatus.PENDING);
        assertThat(deposit.getAmount()).isEqualByComparingTo(SERVICE_PRICE);

        // and — credential của service ACCOUNT_STOCK được giữ chỗ (1/1 đã reserve)
        long available = new TransactionTemplate(transactionManager)
                .execute(s -> inventoryService.availableCount(serviceItemId));
        assertThat(available).as("Credential phải được giữ chỗ cho checkout").isZero();

        // when — tra cứu trạng thái qua GET /api/checkout/{code}/status
        Response statusResponse = given().baseUri(base())
                .header("Authorization", JwtTestUtils.bearer(token))
                .when().get("/api/checkout/" + checkoutCode + "/status")
                .then().statusCode(200)
                .extract().response();

        // then — cùng phiên checkout, vẫn chờ thanh toán
        assertThat(statusResponse.jsonPath().getString("checkoutCode")).isEqualTo(checkoutCode);
        assertThat(statusResponse.jsonPath().getString("status")).isEqualTo("PENDING_PAYMENT");
        assertThat(statusResponse.jsonPath().getString("deposit.depositCode")).isEqualTo(depositCode);
    }

    @Test
    @DisplayName("Checkout 2 lần với cùng idempotencyKey trả cùng phiên, không nhân bản deposit")
    void checkoutService_cungIdempotencyKey_traCungPhien() {
        // given — buyer đã đăng nhập
        String token = JwtTestUtils.login(port, buyer.getEmail(), PASSWORD);
        String idempotencyKey = "checkout-idem-" + UUID.randomUUID();

        // when — checkout lần 1 rồi gửi lại đúng key
        Response first = postCheckout(token, idempotencyKey);
        Response second = postCheckout(token, idempotencyKey);
        assertThat(first.getStatusCode()).as("Checkout lần 1 phải thành công").isEqualTo(200);
        assertThat(second.getStatusCode()).as("Checkout lần 2 phải thành công").isEqualTo(200);
        String firstCall = first.jsonPath().getString("checkoutCode");
        String secondCall = second.jsonPath().getString("checkoutCode");

        // then — idempotency: cùng phiên, deposit không bị nhân bản
        assertThat(secondCall).as("Cùng idempotencyKey phải trả cùng checkoutCode").isEqualTo(firstCall);
        assertThat(depositRequestRepository.countByUser_Id(buyer.getId()))
                .as("Chỉ được tạo đúng 1 deposit cho 1 phiên checkout")
                .isEqualTo(1L);
    }

    private Response postCheckout(String token, String idempotencyKey) {
        return given().baseUri(base())
                .header("Authorization", JwtTestUtils.bearer(token))
                .contentType(ContentType.JSON)
                .body(Map.of(
                        "serviceId", servicePublicId.toString(),
                        "idempotencyKey", idempotencyKey))
                .when().post("/api/checkout/service")
                .then().extract().response();
    }

    private String base() {
        return "http://localhost:" + port;
    }
}
