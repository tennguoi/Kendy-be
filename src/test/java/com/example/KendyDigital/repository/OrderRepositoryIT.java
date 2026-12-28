package com.example.KendyDigital.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.KendyDigital.model.catalog.ServiceCategory;
import com.example.KendyDigital.model.catalog.ServiceItem;
import com.example.KendyDigital.model.catalog.ServiceStatus;
import com.example.KendyDigital.model.catalog.ServiceType;
import com.example.KendyDigital.model.order.OrderRecord;
import com.example.KendyDigital.model.order.OrderStatus;
import com.example.KendyDigital.model.user.UserAccount;
import com.example.KendyDigital.testsupport.builder.UserAccountBuilder;
import jakarta.persistence.OptimisticLockException;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.util.Optional;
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
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Slice test {@code @DataJpaTest} cho {@link OrderRepository} — khoá bi quan
 * {@code findByOrderCodeForUpdate} và optimistic locking {@code @Version} trên PostgreSQL thật.
 * <p>Flyway V1–V11 tạo schema (trong đó có V3__add_optimistic_locking_version); mỗi test rollback.</p>
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("integration")
@Tag("integration")
@Testcontainers
@DisplayName("OrderRepository — khoá đơn hàng & @Version optimistic locking (PostgreSQL thật)")
class OrderRepositoryIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine")
            .withReuse(true);

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private ServiceCategoryRepository serviceCategoryRepository;

    @Autowired
    private ServiceItemRepository serviceItemRepository;

    @Autowired
    private UserAccountRepository userAccountRepository;

    @PersistenceContext
    private EntityManager entityManager;

    private UserAccount user;
    private ServiceItem service;
    private OrderRecord order;
    private String orderCode;

    @BeforeEach
    void setUp() {
        String uniqueSuffix = UUID.randomUUID().toString().substring(0, 8);

        // given — người mua + service (FK bắt buộc của orders)
        user = UserAccountBuilder.aUser()
                .withName("Người mua " + uniqueSuffix)
                .withBalance(500_000)
                .build();
        user = userAccountRepository.save(user);

        ServiceCategory category = new ServiceCategory(
                "Streaming " + uniqueSuffix,
                "streaming-" + uniqueSuffix,
                "Mô tả category streaming",
                1);
        category = serviceCategoryRepository.save(category);

        service = new ServiceItem(
                "Netflix Premium 4K " + uniqueSuffix,
                "netflix-prem-" + uniqueSuffix,
                "Mô tả ngắn",
                "Mô tả đầy đủ",
                BigDecimal.valueOf(65000),
                ServiceType.ACCOUNT_STOCK,
                ServiceStatus.ACTIVE);
        service.updateCategory(category);
        service = serviceItemRepository.save(service);

        orderCode = "ORD-" + uniqueSuffix;
        order = orderRepository.save(new OrderRecord(
                orderCode,
                user,
                service,
                BigDecimal.valueOf(65000),
                "input-" + uniqueSuffix,
                UUID.randomUUID().toString()));
    }

    @Nested
    @DisplayName(" khi khoá bi quan theo orderCode ")
    class FindByOrderCodeForUpdate {

        @Test
        @DisplayName("findByOrderCodeForUpdate trả đúng đơn (kèm user qua join fetch)")
        void findByOrderCodeForUpdate_returnsMatchingOrder() {
            // when — SELECT ... FOR UPDATE trên PostgreSQL
            Optional<OrderRecord> found = orderRepository.findByOrderCodeForUpdate(orderCode);

            // then — đúng đơn vừa seed, đủ dữ liệu nghiệp vụ
            assertThat(found).isPresent();
            OrderRecord locked = found.get();
            assertThat(locked.getId()).isEqualTo(order.getId());
            assertThat(locked.getOrderCode()).isEqualTo(orderCode);
            assertThat(locked.getAmount()).isEqualByComparingTo(new BigDecimal("65000.00"));
            assertThat(locked.getStatus()).isEqualTo(OrderStatus.PROCESSING);
            // join fetch user — truy cập được ngay không cần lazy load thêm
            assertThat(locked.getUser().getEmail()).isEqualTo(user.getEmail());
        }

        @Test
        @DisplayName("orderCode không tồn tại → trả Optional.empty, không lỗi")
        void findByOrderCodeForUpdate_returnsEmpty_whenOrderCodeUnknown() {
            // given — mã đơn chưa từng tồn tại
            String unknownCode = "ORD-" + UUID.randomUUID();

            // when/then
            assertThat(orderRepository.findByOrderCodeForUpdate(unknownCode)).isEmpty();
        }
    }

    @Nested
    @DisplayName(" khi optimistic locking bằng @Version ")
    class OptimisticLocking {

        @Test
        @DisplayName("bản sao cũ (version 0) flush sau khi version đã tăng lên 1 → OptimisticLockException")
        void staleCopyFailsWithOptimisticLock_whenVersionAlreadyIncremented() {
            // given — load 2 bản sao độc lập của cùng một đơn
            entityManager.clear();
            OrderRecord staleCopy = orderRepository.findByOrderCode(orderCode).orElseThrow();
            entityManager.clear(); // tách staleCopy khỏi persistence context để thành bản sao "cũ"
            OrderRecord freshCopy = orderRepository.findByOrderCode(orderCode).orElseThrow();

            assertThat(staleCopy.getVersion()).isEqualTo(0L);
            assertThat(freshCopy.getVersion()).isEqualTo(0L);

            // when — bản sao thứ hai thắng: cập nhật và flush → version tăng 0 → 1
            freshCopy.updateAdminNote("Cập nhật từ phiên mới");
            orderRepository.saveAndFlush(freshCopy);

            // then — version của bản thắng đã tăng
            assertThat(freshCopy.getVersion()).isEqualTo(1L);

            // and — bản sao cũ (version 0) flush → xung đột optimistic lock
            staleCopy.updateAdminNote("Cập nhật từ phiên đã cũ");
            assertThatThrownBy(() -> orderRepository.saveAndFlush(staleCopy))
                    .isInstanceOfAny(OptimisticLockException.class, OptimisticLockingFailureException.class);
        }

        @Test
        @DisplayName("cập nhật tuần tự (load lại sau mỗi lần flush) → version tăng đều, không xung đột")
        void sequentialUpdates_incrementVersion_withoutConflict() {
            // given — load lại entity sau clear để luôn "mới"
            entityManager.clear();
            OrderRecord managed = orderRepository.findByOrderCode(orderCode).orElseThrow();
            assertThat(managed.getVersion()).isEqualTo(0L);

            // when — lần cập nhật thứ nhất
            managed.updateAdminNote("Lần 1");
            orderRepository.saveAndFlush(managed);

            // then — version tăng lên 1
            assertThat(managed.getVersion()).isEqualTo(1L);

            // when — load lại rồi cập nhật lần thứ hai
            entityManager.clear();
            OrderRecord reloaded = orderRepository.findByOrderCode(orderCode).orElseThrow();
            reloaded.updateAdminNote("Lần 2");
            orderRepository.saveAndFlush(reloaded);

            // then — version tăng lên 2, không ném exception
            assertThat(reloaded.getVersion()).isEqualTo(2L);
            assertThat(orderRepository.findByOrderCode(orderCode).orElseThrow().getAdminNote())
                    .isEqualTo("Lần 2");
        }
    }
}
