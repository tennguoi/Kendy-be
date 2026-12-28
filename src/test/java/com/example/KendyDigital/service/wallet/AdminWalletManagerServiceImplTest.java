package com.example.KendyDigital.service.wallet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mockito;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;

import com.example.KendyDigital.dto.user.request.AdminWalletAdjustmentRequest;
import com.example.KendyDigital.dto.wallet.response.WalletTransactionResponse;
import com.example.KendyDigital.model.user.UserAccount;
import com.example.KendyDigital.model.user.UserRole;
import com.example.KendyDigital.model.wallet.WalletTransaction;
import com.example.KendyDigital.model.wallet.WalletTransactionDirection;
import com.example.KendyDigital.model.wallet.WalletTransactionType;
import com.example.KendyDigital.repository.UserAccountRepository;
import com.example.KendyDigital.repository.WalletTransactionRepository;
import com.example.KendyDigital.service.audit.AuditService;
import com.example.KendyDigital.service.notification.UserNotificationService;
import com.example.KendyDigital.service.wallet.impl.AdminWalletManagerServiceImpl;
import com.example.KendyDigital.testsupport.builder.UserAccountBuilder;

/**
 * Unit test admin điều chỉnh số dư ví — thao tác tiền quyền lực cao nên phải
 * kiểm tra chặt: đúng role, xác nhận mật khẩu với giao dịch lớn, ghi audit.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("AdminWalletManagerServiceImpl — admin điều chỉnh ví")
class AdminWalletManagerServiceImplTest {

    private static final Long ADMIN_ID = 1L;
    private static final UUID TARGET_PUBLIC_ID = UUID.randomUUID();
    private static final Long TARGET_ID = 42L;

    @Mock
    private WalletTransactionRepository walletTransactionRepository;
    @Mock
    private UserAccountRepository userAccountRepository;
    @Mock
    private WalletLedgerService walletLedgerService;
    @Mock
    private AuditService auditService;
    @Mock
    private PasswordEncoder passwordEncoder;
    @Mock
    private UserNotificationService userNotificationService;

    @InjectMocks
    private AdminWalletManagerServiceImpl adminWalletManagerService;

    private UserAccount admin;
    private UserAccount target;

    @BeforeEach
    void setUp() {
        admin = UserAccountBuilder.aUser().withId(ADMIN_ID).withRole(UserRole.ADMIN)
                .withPasswordHash("encoded-password").build();
        target = UserAccountBuilder.aUser().withId(TARGET_ID).build();
        Mockito.lenient().when(userAccountRepository.findByPublicIdForUpdate(TARGET_PUBLIC_ID))
                .thenReturn(Optional.of(target));
    }

    private WalletTransaction ledgerResult(WalletTransactionDirection direction) {
        return new WalletTransaction("WT000000000001", target, WalletTransactionType.ADMIN_ADJUST,
                direction, new BigDecimal("50000.00"), BigDecimal.ZERO, new BigDecimal("50000.00"),
                "ADMIN_WALLET_ADJUSTMENT", TARGET_ID, "test", ADMIN_ID);
    }

    @Nested
    @DisplayName(" phân quyền ")
    class Authorization {

        @ParameterizedTest(name = "[{index}] role = {0} → 403")
        @EnumSource(value = UserRole.class, names = {"USER"})
        @DisplayName("role không phải ADMIN/SUPER_ADMIN → 403")
        void throws403_whenRoleIsNotAdmin(UserRole role) {
            // given
            admin.setRole(role);
            given(userAccountRepository.findById(ADMIN_ID)).willReturn(Optional.of(admin));

            // when/then
            assertThatThrownBy(() -> adminWalletManagerService.adjustWallet(ADMIN_ID, TARGET_PUBLIC_ID,
                    new AdminWalletAdjustmentRequest(WalletTransactionDirection.CREDIT,
                            new BigDecimal("100"), "reason", null)))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));

            verify(walletLedgerService, never()).credit(any(), any(), any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("admin không tồn tại → 404")
        void throws404_whenAdminNotFound() {
            given(userAccountRepository.findById(ADMIN_ID)).willReturn(Optional.empty());

            assertThatThrownBy(() -> adminWalletManagerService.adjustWallet(ADMIN_ID, TARGET_PUBLIC_ID,
                    new AdminWalletAdjustmentRequest(WalletTransactionDirection.CREDIT,
                            new BigDecimal("100"), "reason", null)))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        }
    }

    @Nested
    @DisplayName(" xác nhận mật khẩu cho giao dịch lớn (≥ 1.000đ) ")
    class ConfirmationPassword {

        @Test
        @DisplayName("≥ ngưỡng mà thiếu mật khẩu xác nhận → 403, không trừ/cộng tiền")
        void throws403_whenLargeAmountWithoutConfirmationPassword() {
            given(userAccountRepository.findById(ADMIN_ID)).willReturn(Optional.of(admin));

            assertThatThrownBy(() -> adminWalletManagerService.adjustWallet(ADMIN_ID, TARGET_PUBLIC_ID,
                    new AdminWalletAdjustmentRequest(WalletTransactionDirection.CREDIT,
                            new BigDecimal("1000"), "large credit", null)))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));

            verify(walletLedgerService, never()).credit(any(), any(), any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("mật khẩu xác nhận sai → 403")
        void throws403_whenConfirmationPasswordWrong() {
            given(userAccountRepository.findById(ADMIN_ID)).willReturn(Optional.of(admin));
            given(passwordEncoder.matches("wrong", "encoded-password")).willReturn(false);

            assertThatThrownBy(() -> adminWalletManagerService.adjustWallet(ADMIN_ID, TARGET_PUBLIC_ID,
                    new AdminWalletAdjustmentRequest(WalletTransactionDirection.DEBIT,
                            new BigDecimal("2000"), "large debit", "wrong")))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));

            verify(passwordEncoder).matches("wrong", "encoded-password");
        }

        @Test
        @DisplayName("dưới ngưỡng → không yêu cầu mật khẩu xác nhận")
        void skipsConfirmation_whenAmountBelowThreshold() {
            given(userAccountRepository.findById(ADMIN_ID)).willReturn(Optional.of(admin));
            given(walletLedgerService.credit(eq(TARGET_ID), any(), any(), any(), any(), any(), any()))
                    .willReturn(ledgerResult(WalletTransactionDirection.CREDIT));

            adminWalletManagerService.adjustWallet(ADMIN_ID, TARGET_PUBLIC_ID,
                    new AdminWalletAdjustmentRequest(WalletTransactionDirection.CREDIT,
                            new BigDecimal("999"), "small credit", null));

            verifyNoPasswordCheck();
        }

        @Test
        @DisplayName("đúng mật khẩu xác nhận → cho phép giao dịch lớn")
        void acceptsLargeAmount_whenConfirmationPasswordCorrect() {
            given(userAccountRepository.findById(ADMIN_ID)).willReturn(Optional.of(admin));
            given(passwordEncoder.matches("admin-pass", "encoded-password")).willReturn(true);
            given(walletLedgerService.debit(eq(TARGET_ID), any(), any(), any(), any(), any(), any()))
                    .willReturn(ledgerResult(WalletTransactionDirection.DEBIT));

            WalletTransactionResponse response = adminWalletManagerService.adjustWallet(ADMIN_ID,
                    TARGET_PUBLIC_ID,
                    new AdminWalletAdjustmentRequest(WalletTransactionDirection.DEBIT,
                            new BigDecimal("5000"), "correction", "admin-pass"));

            assertThat(response.direction()).isEqualTo(WalletTransactionDirection.DEBIT);
        }

        private void verifyNoPasswordCheck() {
            verify(passwordEncoder, never()).matches(any(), any());
        }
    }

    @Nested
    @DisplayName(" ghi sổ + audit + thông báo ")
    class LedgerAuditAndNotification {

        @BeforeEach
        void allowAdmin() {
            given(userAccountRepository.findById(ADMIN_ID)).willReturn(Optional.of(admin));
        }

        @Test
        @DisplayName("CREDIT → ghi ledger với type ADMIN_ADJUST và reference ADMIN_WALLET_ADJUSTMENT")
        void creditsLedger_withAdminAdjustType() {
            given(passwordEncoder.matches("admin-pass", "encoded-password")).willReturn(true);
            given(walletLedgerService.credit(eq(TARGET_ID), eq(new BigDecimal("1000.00")),
                    eq(WalletTransactionType.ADMIN_ADJUST), eq("ADMIN_WALLET_ADJUSTMENT"),
                    eq(TARGET_ID), eq("hoàn cred"), eq(ADMIN_ID)))
                    .willReturn(ledgerResult(WalletTransactionDirection.CREDIT));

            adminWalletManagerService.adjustWallet(ADMIN_ID, TARGET_PUBLIC_ID,
                    new AdminWalletAdjustmentRequest(WalletTransactionDirection.CREDIT,
                            new BigDecimal("1000.00"), "hoàn cred", "admin-pass"));

            verify(walletLedgerService).credit(eq(TARGET_ID), eq(new BigDecimal("1000.00")),
                    eq(WalletTransactionType.ADMIN_ADJUST), eq("ADMIN_WALLET_ADJUSTMENT"),
                    eq(TARGET_ID), eq("hoàn cred"), eq(ADMIN_ID));
            verifyAuditAndNotification("CREDIT");
        }

        @Test
        @DisplayName("DEBIT → ghi ledger debit với type ADMIN_ADJUST")
        void debitsLedger_withAdminAdjustType() {
            given(walletLedgerService.debit(eq(TARGET_ID), any(), eq(WalletTransactionType.ADMIN_ADJUST),
                    any(), any(), any(), eq(ADMIN_ID)))
                    .willReturn(ledgerResult(WalletTransactionDirection.DEBIT));

            adminWalletManagerService.adjustWallet(ADMIN_ID, TARGET_PUBLIC_ID,
                    new AdminWalletAdjustmentRequest(WalletTransactionDirection.DEBIT,
                            new BigDecimal("300"), "sửa lỗi", null));

            ArgumentCaptor<BigDecimal> amountCaptor = ArgumentCaptor.forClass(BigDecimal.class);
            verify(walletLedgerService).debit(eq(TARGET_ID), amountCaptor.capture(),
                    eq(WalletTransactionType.ADMIN_ADJUST), eq("ADMIN_WALLET_ADJUSTMENT"),
                    eq(TARGET_ID), eq("sửa lỗi"), eq(ADMIN_ID));
            assertThat(amountCaptor.getValue()).isEqualByComparingTo(new BigDecimal("300"));
            verifyAuditAndNotification("DEBIT");
        }

        @Test
        @DisplayName("user mục tiêu không tồn tại → 404")
        void throws404_whenTargetUserNotFound() {
            given(userAccountRepository.findByPublicIdForUpdate(TARGET_PUBLIC_ID))
                    .willReturn(Optional.empty());

            assertThatThrownBy(() -> adminWalletManagerService.adjustWallet(ADMIN_ID, TARGET_PUBLIC_ID,
                    new AdminWalletAdjustmentRequest(WalletTransactionDirection.CREDIT,
                            new BigDecimal("100"), "reason", null)))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));

            verify(walletLedgerService, never()).credit(any(), any(), any(), any(), any(), any(), any());
            verify(auditService, never()).recordAdmin(anyLong(), any(), any(), any(), any());
        }

        private void verifyAuditAndNotification(String direction) {
            verify(auditService).recordAdmin(eq(ADMIN_ID), eq("ADMIN_WALLET_ADJUSTED"),
                    eq("USER"), eq(TARGET_ID), any());
            verify(userNotificationService).create(eq(TARGET_ID), any(), any(), eq("WALLET"), any());
        }
    }
}
