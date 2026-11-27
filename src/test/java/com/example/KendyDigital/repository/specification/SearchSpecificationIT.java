package com.example.KendyDigital.repository.specification;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.KendyDigital.model.catalog.ServiceCategory;
import com.example.KendyDigital.model.catalog.ServiceItem;
import com.example.KendyDigital.model.catalog.ServiceStatus;
import com.example.KendyDigital.model.catalog.ServiceType;
import com.example.KendyDigital.model.deposit.DepositRequest;
import com.example.KendyDigital.model.deposit.DepositStatus;
import com.example.KendyDigital.model.order.OrderRecord;
import com.example.KendyDigital.model.order.OrderStatus;
import com.example.KendyDigital.model.security.SecurityEvent;
import com.example.KendyDigital.model.security.SecurityEventType;
import com.example.KendyDigital.model.security.SecuritySeverity;
import com.example.KendyDigital.model.user.UserAccount;
import com.example.KendyDigital.model.user.UserRole;
import com.example.KendyDigital.model.user.UserStatus;
import com.example.KendyDigital.repository.DepositRequestRepository;
import com.example.KendyDigital.repository.OrderRepository;
import com.example.KendyDigital.repository.SecurityEventRepository;
import com.example.KendyDigital.repository.ServiceCategoryRepository;
import com.example.KendyDigital.repository.ServiceItemRepository;
import com.example.KendyDigital.repository.UserAccountRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Slice test {@code @DataJpaTest} cho các bộ JPA Specification, chạy trên PostgreSQL thật
 * (Testcontainers) với Flyway V1–V11 tạo schema thật; mỗi test method rollback trong transaction.
 * <p>Seed dữ liệu unique (UUID) bằng repository ngay trong {@code @BeforeEach}.</p>
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("integration")
@Tag("integration")
@Testcontainers
@DisplayName("SearchSpecification — query Specification trên PostgreSQL thật (Flyway V1–V11)")
class SearchSpecificationIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine")
            .withReuse(true);

    @Autowired
    private ServiceItemRepository serviceItemRepository;

    @Autowired
    private ServiceCategoryRepository serviceCategoryRepository;

    @Autowired
    private UserAccountRepository userAccountRepository;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private DepositRequestRepository depositRequestRepository;

    @Autowired
    private SecurityEventRepository securityEventRepository;

    private ServiceCategory testCategory;
    private ServiceItem testService1;
    private ServiceItem testService2;
    private UserAccount testUser1;
    private UserAccount testUser2;
    private OrderRecord testOrder1;
    private DepositRequest testDeposit1;

    @BeforeEach
    void setUp() {
        String uniqueSuffix = UUID.randomUUID().toString().substring(0, 8);
        testCategory = new ServiceCategory(
                "Streaming " + uniqueSuffix,
                "streaming-" + uniqueSuffix,
                "Streaming services description",
                1);
        testCategory = serviceCategoryRepository.save(testCategory);

        testService1 = new ServiceItem(
                "Netflix Premium 4K " + uniqueSuffix,
                "netflix-prem-" + uniqueSuffix,
                "Best 4K UHD streaming account",
                "Full description of netflix premium",
                BigDecimal.valueOf(65000),
                ServiceType.ACCOUNT_STOCK,
                ServiceStatus.ACTIVE);
        testService1.updateCategory(testCategory);
        testService1.setFeatured(true);
        testService1.setPublicVisible(true);
        testService1 = serviceItemRepository.save(testService1);

        testService2 = new ServiceItem(
                "Spotify Family Slot " + uniqueSuffix,
                "spotify-fam-" + uniqueSuffix,
                "Music on demand without ads",
                "Full description of spotify family",
                BigDecimal.valueOf(35000),
                ServiceType.ACCOUNT_STOCK,
                ServiceStatus.ACTIVE);
        testService2.updateCategory(testCategory);
        testService2.setFeatured(false);
        testService2.setPublicVisible(true);
        testService2 = serviceItemRepository.save(testService2);

        testUser1 = new UserAccount(
                "Nguyen Van Tester " + uniqueSuffix,
                "tester." + uniqueSuffix + "@kendydigital.com",
                "0987654321",
                "hashedpassword");
        testUser1.setRole(UserRole.USER);
        testUser1.setStatus(UserStatus.ACTIVE);
        testUser1 = userAccountRepository.save(testUser1);

        testUser2 = new UserAccount(
                "Tran Admin Locked " + uniqueSuffix,
                "admin.locked." + uniqueSuffix + "@kendydigital.com",
                "0912345678",
                "hashedpassword");
        testUser2.setRole(UserRole.ADMIN);
        testUser2.setStatus(UserStatus.LOCKED);
        testUser2 = userAccountRepository.save(testUser2);

        testOrder1 = new OrderRecord(
                "ORD-" + uniqueSuffix,
                testUser1,
                testService1,
                BigDecimal.valueOf(65000),
                "customer-note-" + uniqueSuffix,
                UUID.randomUUID().toString());
        testOrder1 = orderRepository.save(testOrder1);

        testDeposit1 = new DepositRequest(
                "DEP-" + uniqueSuffix,
                testUser1,
                BigDecimal.valueOf(100000),
                "MBBANK",
                "0987654321",
                "KENDY DIGITAL",
                "DEP-" + uniqueSuffix,
                Instant.now().plusSeconds(1800));
        testDeposit1 = depositRequestRepository.save(testDeposit1);
    }

    @Nested
    @DisplayName(" khi lọc ServiceItem công khai ")
    class ServiceItemSearch {

        @Test
        @DisplayName("khớp tên service không phân biệt hoa thường")
        void matchesServiceName_caseInsensitive() {
            // given — 2 service cùng category, chỉ service1 chứa "netflix"
            var spec = ServiceItemSpecifications.searchPublic("netflix", null, null, null);

            // when
            List<ServiceItem> results = serviceItemRepository.findAll(spec, PageRequest.of(0, 10)).getContent();

            // then — thấy service1, không thấy service2
            assertThat(results).isNotEmpty();
            assertThat(results).extracting(ServiceItem::getId)
                    .contains(testService1.getId())
                    .doesNotContain(testService2.getId());
        }

        @Test
        @DisplayName("khớp theo category slug và cờ featured")
        void matchesCategorySlug_andFeaturedFlag() {
            // given — spec lọc theo slug của category và featured = true
            var specFeatured = ServiceItemSpecifications.searchPublic(null, null, testCategory.getSlug(), true);

            // when
            List<ServiceItem> results = serviceItemRepository.findAll(specFeatured, PageRequest.of(0, 10)).getContent();

            // then — service1 (featured) được giữ, service2 (không featured) bị loại
            assertThat(results).extracting(ServiceItem::getId)
                    .contains(testService1.getId())
                    .doesNotContain(testService2.getId());
        }
    }

    @Nested
    @DisplayName(" khi admin lọc UserAccount ")
    class UserAccountSearch {

        @Test
        @DisplayName("khớp email một phần và lọc theo status")
        void matchesPartialEmail_andStatusFilter() {
            // given — user1 ACTIVE, user2 LOCKED, cùng domain kendydigital.com
            var spec = UserAccountSpecifications.searchAdmin("kendydigital.com", UserStatus.ACTIVE);

            // when
            List<UserAccount> results = userAccountRepository.findAll(spec, PageRequest.of(0, 10)).getContent();

            // then — chỉ user1 (ACTIVE) thỏa
            assertThat(results).extracting(UserAccount::getId)
                    .contains(testUser1.getId())
                    .doesNotContain(testUser2.getId());
        }

        @Test
        @DisplayName("khớp theo số điện thoại")
        void matchesByPhoneNumber() {
            // given — user2 có phone 0912345678
            var spec = UserAccountSpecifications.searchAdmin("0912345678", null);

            // when
            List<UserAccount> results = userAccountRepository.findAll(spec, PageRequest.of(0, 10)).getContent();

            // then — thấy user2 theo phone
            assertThat(results).extracting(UserAccount::getId)
                    .contains(testUser2.getId());
        }
    }

    @Nested
    @DisplayName(" khi lọc OrderRecord ")
    class OrderSearch {

        @Test
        @DisplayName("khớp theo orderCode (admin) và theo user + keyword + status (user)")
        void matchesByOrderCode_andByUserEmail() {
            // given — spec admin lọc theo orderCode
            var specByCode = OrderSpecifications.searchAdmin(testOrder1.getOrderCode(), null, null, null, null);

            // when
            List<OrderRecord> results = orderRepository.findAll(specByCode, PageRequest.of(0, 10)).getContent();

            // then — thấy đúng đơn đã seed
            assertThat(results).extracting(OrderRecord::getId)
                    .contains(testOrder1.getId());

            // given — spec user lọc theo keyword "netflix" + status PROCESSING
            var specByUser = OrderSpecifications.searchUser(testUser1.getId(), "netflix", OrderStatus.PROCESSING);

            // when
            List<OrderRecord> userOrders = orderRepository.findAll(specByUser, PageRequest.of(0, 10)).getContent();

            // then — đơn của user1 vẫn được tìm thấy
            assertThat(userOrders).extracting(OrderRecord::getId)
                    .contains(testOrder1.getId());
        }
    }

    @Nested
    @DisplayName(" khi lọc DepositRequest ")
    class DepositSearch {

        @Test
        @DisplayName("khớp theo depositCode và trạng thái PENDING")
        void matchesByDepositCode_andStatus() {
            // given — spec admin lọc theo depositCode + PENDING
            var spec = DepositRequestSpecifications.searchAdmin(testDeposit1.getDepositCode(), DepositStatus.PENDING, null, null, null);

            // when
            List<DepositRequest> results = depositRequestRepository.findAll(spec, PageRequest.of(0, 10)).getContent();

            // then — thấy đúng phiếu nạp đã seed
            assertThat(results).isNotEmpty();
            assertThat(results).extracting(DepositRequest::getId)
                    .contains(testDeposit1.getId());
        }
    }

    @Nested
    @DisplayName(" khi lọc SecurityEvent ")
    class SecurityEventSearch {

        @Test
        @DisplayName("khớp theo IP, userId và mức độ nghiêm trọng")
        void matchesByIp_userId_andSeverity() {
            // given — 1 event đăng nhập thành công từ IP cố định
            SecurityEvent event = new SecurityEvent(
                    SecurityEventType.LOGIN_SUCCESS,
                    SecuritySeverity.LOW,
                    "192.168.1.100",
                    testUser1.getId(),
                    null,
                    "POST",
                    "/api/auth/login",
                    "Mozilla/5.0",
                    "fp-12345",
                    "{\"device\":\"Chrome\"}");
            final SecurityEvent savedEvent = securityEventRepository.save(event);

            // when — lọc theo đủ 3 tiêu chí
            var spec = SecurityEventSpecifications.searchEvents(
                    SecurityEventType.LOGIN_SUCCESS,
                    SecuritySeverity.LOW,
                    "192.168.1.100",
                    testUser1.getId(),
                    null,
                    null);
            List<SecurityEvent> results = securityEventRepository.findAll(spec, PageRequest.of(0, 10)).getContent();

            // then — thấy đúng event vừa lưu
            assertThat(results).isNotEmpty();
            assertThat(results).extracting(SecurityEvent::getId)
                    .contains(savedEvent.getId());
        }
    }
}
