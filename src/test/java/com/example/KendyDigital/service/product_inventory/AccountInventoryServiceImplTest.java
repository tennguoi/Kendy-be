package com.example.KendyDigital.service.product_inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import com.example.KendyDigital.model.catalog.ServiceItem;
import com.example.KendyDigital.model.catalog.ServiceStatus;
import com.example.KendyDigital.model.catalog.ServiceType;
import com.example.KendyDigital.model.checkout.CheckoutSession;
import com.example.KendyDigital.model.inventory.AccountCredential;
import com.example.KendyDigital.model.inventory.AccountCredentialStatus;
import com.example.KendyDigital.model.user.UserAccount;
import com.example.KendyDigital.model.user.UserRole;
import com.example.KendyDigital.repository.AccountCredentialRepository;
import com.example.KendyDigital.repository.ServiceItemRepository;
import com.example.KendyDigital.repository.StockImportBatchRepository;
import com.example.KendyDigital.service.audit.AuditService;
import com.example.KendyDigital.service.product_inventory.helper.CredentialCsvParser;
import com.example.KendyDigital.service.product_inventory.helper.CredentialHasher;
import com.example.KendyDigital.service.product_inventory.impl.AccountInventoryServiceImpl;
import com.example.KendyDigital.service.user_management.AdminRoleService;
import com.example.KendyDigital.testsupport.builder.UserAccountBuilder;

import jakarta.persistence.EntityManager;

/**
 * Unit test {@link AccountInventoryServiceImpl} — kho credential.
 * <p>Trọng tâm: gán credential theo checkout (mỗi credential chỉ giao 1 lần),
 * đếm tồn kho, reveal chỉ admin có quyền + luôn ghi audit.</p>
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("AccountInventoryServiceImpl — kho credential")
class AccountInventoryServiceImplTest {

    private static final Long SERVICE_ID = 5L;
    private static final Long CHECKOUT_ID = 77L;
    private static final Long USER_ID = 7L;
    private static final Long ADMIN_ID = 1L;

    @Mock
    private AccountCredentialRepository accountCredentialRepository;
    @Mock
    private ServiceItemRepository serviceItemRepository;
    @Mock
    private AuditService auditService;
    @Mock
    private AdminRoleService adminRoleService;
    @Mock
    private EntityManager entityManager;
    @Mock
    private StockImportBatchRepository stockImportBatchRepository;
    @Mock
    private CredentialCsvParser credentialCsvParser;

    private AccountInventoryServiceImpl inventoryService;

    private ServiceItem service;

    @BeforeEach
    void setUp() {
        // CredentialHasher là hàm thuần (SHA-256) → dùng thật, chỉ mock ranh giới ngoài
        inventoryService = new AccountInventoryServiceImpl(accountCredentialRepository, serviceItemRepository,
                auditService, adminRoleService, entityManager, stockImportBatchRepository,
                credentialCsvParser, new CredentialHasher());
        service = aService();
    }

    // ---------- helpers ----------

    private static ServiceItem aService() {
        ServiceItem item = new ServiceItem("Dịch vụ kho", "slug-" + UUID.randomUUID(), null, null,
                BigDecimal.valueOf(100000), ServiceType.MANUAL, ServiceStatus.ACTIVE);
        item.setId(SERVICE_ID);
        return item;
    }

    private AccountCredential anAvailableCredential() {
        return new AccountCredential(service,
                "buyer-" + UUID.randomUUID().toString().substring(0, 8) + "@mail.com",
                "P@ssw0rd!", null, null, null, null, null, null);
    }

    private CheckoutSession aCheckout(UserAccount user) {
        return new CheckoutSession("CK-" + UUID.randomUUID(), user, service, null, null, "idem-" + UUID.randomUUID());
    }

    @Nested
    @DisplayName(" khi GÁN credential theo checkout ")
    class AssignForOrder {

        @Test
        @DisplayName("reserve credential AVAILABLE cho checkout → sang RESERVED, gán đúng user/hạn giữ, có audit")
        void reservesAvailableCredential_forCheckout() {
            // given
            AccountCredential credential = anAvailableCredential();
            UserAccount user = UserAccountBuilder.aUser().withId(USER_ID).build();
            CheckoutSession checkout = aCheckout(user);
            Instant reservedUntil = Instant.now().plusSeconds(600);
            given(accountCredentialRepository.findExpiredReservations(any(Instant.class), any(Pageable.class)))
                    .willReturn(List.of());
            given(accountCredentialRepository.findAvailableForDelivery(eq(SERVICE_ID), any(Pageable.class)))
                    .willReturn(List.of(credential));

            // when
            AccountCredential reserved = inventoryService.reserveForCheckout(SERVICE_ID, checkout, user, reservedUntil);

            // then
            assertThat(reserved).isSameAs(credential);
            assertThat(credential.getStatus()).isEqualTo(AccountCredentialStatus.RESERVED);
            assertThat(credential.getReservedByUser()).isSameAs(user);
            assertThat(credential.getReservedCheckout()).isSameAs(checkout);
            assertThat(credential.getReservedUntil()).isEqualTo(reservedUntil);
            verify(auditService).recordSystem(eq("ACCOUNT_CREDENTIAL_RESERVED"), eq("ACCOUNT_CREDENTIAL"),
                    isNull(), contains("userId=" + USER_ID));
        }

        @Test
        @DisplayName("mỗi credential chỉ giao 1 lần: đã reserve thì lần lấy tiếp theo hết hàng → 409")
        void reservesEachCredentialOnlyOnce_thenNoMoreAvailable() {
            // given — kho có duy nhất 1 credential; lần gọi 2 không còn AVAILABLE nào
            AccountCredential credential = anAvailableCredential();
            UserAccount user = UserAccountBuilder.aUser().withId(USER_ID).build();
            given(accountCredentialRepository.findExpiredReservations(any(Instant.class), any(Pageable.class)))
                    .willReturn(List.of());
            given(accountCredentialRepository.findAvailableForDelivery(eq(SERVICE_ID), any(Pageable.class)))
                    .willReturn(List.of(credential), List.of());

            // when — lần 1 thành công
            inventoryService.reserveForCheckout(SERVICE_ID, aCheckout(user), user, Instant.now().plusSeconds(600));
            assertThat(credential.getStatus()).isEqualTo(AccountCredentialStatus.RESERVED);

            // then — lần 2 (khách khác) không còn hàng để gán
            assertThatThrownBy(() -> inventoryService.takeAvailableForOrder(SERVICE_ID))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
                    .hasMessageContaining("No account credentials available for this service");
        }
    }

    @Nested
    @DisplayName(" khi LẤY credential đã reserve ")
    class TakeReserved {

        @Test
        @DisplayName("đúng chủ reservation, còn hạn → trả credential")
        void returnsReservedCredential_forOwner() {
            // given
            UserAccount user = UserAccountBuilder.aUser().withId(USER_ID).build();
            AccountCredential credential = anAvailableCredential();
            credential.reserve(aCheckout(user), user, Instant.now().plusSeconds(600));
            given(accountCredentialRepository.findReservedForCheckout(SERVICE_ID, CHECKOUT_ID))
                    .willReturn(Optional.of(credential));

            // when
            AccountCredential result = inventoryService.takeReservedForOrder(SERVICE_ID, CHECKOUT_ID, USER_ID);

            // then
            assertThat(result).isSameAs(credential);
        }

        @Test
        @DisplayName("user khác lấy credential đã reserve của người khác → 409")
        void rejectsOtherUser_takingReservedCredential() {
            // given
            UserAccount owner = UserAccountBuilder.aUser().withId(8L).build();
            AccountCredential credential = anAvailableCredential();
            credential.reserve(aCheckout(owner), owner, Instant.now().plusSeconds(600));
            given(accountCredentialRepository.findReservedForCheckout(SERVICE_ID, CHECKOUT_ID))
                    .willReturn(Optional.of(credential));

            // when/then
            assertThatThrownBy(() -> inventoryService.takeReservedForOrder(SERVICE_ID, CHECKOUT_ID, USER_ID))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
                    .hasMessageContaining("Reserved account credential does not belong to this user");
        }
    }

    @Nested
    @DisplayName(" khi REVEAL credential (chỉ admin) ")
    class Reveal {

        @Test
        @DisplayName("SUPER_ADMIN mở khoá không cần check permission, trả đủ secret + ghi audit REVEALED")
        void allowsSuperAdmin_andWritesAudit() {
            // given
            AccountCredential credential = anAvailableCredential();
            given(accountCredentialRepository.findByPublicId(credential.getPublicId()))
                    .willReturn(Optional.of(credential));

            // when
            var response = inventoryService.reveal(ADMIN_ID, UserRole.SUPER_ADMIN, credential.getPublicId());

            // then — secret lộ ra cho admin
            assertThat(response.loginIdentifier()).isEqualTo(credential.getLoginIdentifier());
            assertThat(response.passwordSecret()).isEqualTo("P@ssw0rd!");
            // then — mỗi lần reveal bắt buộc có audit
            verify(auditService).recordAdmin(eq(ADMIN_ID), eq("ACCOUNT_CREDENTIAL_REVEALED"),
                    eq("ACCOUNT_CREDENTIAL"), isNull(), anyString());
            verifyNoInteractions(adminRoleService);
        }

        @Test
        @DisplayName("ADMIN có quyền CREDENTIAL_VIEW → được reveal + audit")
        void allowsAdmin_withCredentialViewPermission() {
            // given
            AccountCredential credential = anAvailableCredential();
            given(accountCredentialRepository.findByPublicId(credential.getPublicId()))
                    .willReturn(Optional.of(credential));
            given(adminRoleService.getUserEffectivePermissions(ADMIN_ID)).willReturn(List.of("CREDENTIAL_VIEW"));

            // when
            inventoryService.reveal(ADMIN_ID, UserRole.ADMIN, credential.getPublicId());

            // then
            verify(auditService).recordAdmin(eq(ADMIN_ID), eq("ACCOUNT_CREDENTIAL_REVEALED"),
                    eq("ACCOUNT_CREDENTIAL"), isNull(), anyString());
        }

        @ParameterizedTest(name = "[{index}] role = {0} → 403")
        @CsvSource({
                "USER, Admin permission required",
                "ADMIN, Credential view permission required"
        })
        @DisplayName("thiếu quyền (user thường / admin không có permission) → 403, không audit")
        void rejectsReveal_whenRoleLacksPermission(UserRole role, String expectedMessage) {
            // given — chỉ ADMIN mới đi tiếp tới bước check permission chi tiết
            if (role == UserRole.ADMIN) {
                given(adminRoleService.getUserEffectivePermissions(ADMIN_ID)).willReturn(List.of());
            }

            // when/then
            assertThatThrownBy(() -> inventoryService.reveal(ADMIN_ID, role, UUID.randomUUID()))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN))
                    .hasMessageContaining(expectedMessage);

            verifyNoInteractions(auditService);
        }
    }

    @Nested
    @DisplayName(" khi ĐẾM và TRẢ tồn kho ")
    class StockCounting {

        @Test
        @DisplayName("availableCount đếm đúng số credential AVAILABLE của service")
        void countsAvailableCredentials() {
            // given
            given(accountCredentialRepository.countByService_IdAndStatus(SERVICE_ID, AccountCredentialStatus.AVAILABLE))
                    .willReturn(3L);

            // when
            long count = inventoryService.availableCount(SERVICE_ID);

            // then
            assertThat(count).isEqualTo(3L);
        }

        @Test
        @DisplayName("huỷ reservation theo checkout → credential về lại AVAILABLE, có audit")
        void releasesReservation_backToAvailable() {
            // given
            UserAccount user = UserAccountBuilder.aUser().withId(USER_ID).build();
            AccountCredential credential = anAvailableCredential();
            credential.reserve(aCheckout(user), user, Instant.now().plusSeconds(600));
            given(accountCredentialRepository.findReservedByCheckoutId(CHECKOUT_ID))
                    .willReturn(Optional.of(credential));

            // when
            inventoryService.releaseReservationForCheckout(CHECKOUT_ID);

            // then — hàng quay lại kho
            assertThat(credential.getStatus()).isEqualTo(AccountCredentialStatus.AVAILABLE);
            assertThat(credential.getReservedCheckout()).isNull();
            assertThat(credential.getReservedByUser()).isNull();
            verify(auditService).recordSystem(eq("ACCOUNT_CREDENTIAL_RESERVATION_RELEASED"),
                    eq("ACCOUNT_CREDENTIAL"), isNull(), contains("checkoutId=" + CHECKOUT_ID));
        }
    }
}
