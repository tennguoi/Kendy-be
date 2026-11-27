package com.example.KendyDigital.service.wallet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.math.BigDecimal;
import java.util.Optional;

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
import org.mockito.Mockito;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import com.example.KendyDigital.common.CodeGenerator;
import com.example.KendyDigital.model.user.UserAccount;
import com.example.KendyDigital.model.wallet.WalletTransaction;
import com.example.KendyDigital.model.wallet.WalletTransactionDirection;
import com.example.KendyDigital.model.wallet.WalletTransactionType;
import com.example.KendyDigital.repository.UserAccountRepository;
import com.example.KendyDigital.repository.WalletTransactionRepository;
import com.example.KendyDigital.service.wallet.impl.WalletLedgerServiceImpl;
import com.example.KendyDigital.testsupport.builder.UserAccountBuilder;

/**
 * Unit test sổ cái ví — trái tim của mọi luồng tiền.
 * <p>Ghi sổ đúng = balanceBefore/balanceAfter khớp, không âm ví, khoá bi quan được gọi.</p>
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("WalletLedgerServiceImpl — ghi sổ ví")
class WalletLedgerServiceImplTest {

    private static final Long USER_ID = 42L;

    @Mock
    private WalletTransactionRepository walletTransactionRepository;
    @Mock
    private UserAccountRepository userAccountRepository;
    @Mock
    private CodeGenerator codeGenerator;

    @InjectMocks
    private WalletLedgerServiceImpl walletLedgerService;

    private UserAccount user;

    @BeforeEach
    void setUp() {
        user = UserAccountBuilder.aUser().withId(USER_ID).withBalance(100_000).build();
        Mockito.lenient().when(userAccountRepository.findByIdForUpdate(USER_ID)).thenReturn(Optional.of(user));
        Mockito.lenient().when(walletTransactionRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        Mockito.lenient().when(codeGenerator.generate("WT", 12)).thenReturn("WT000000000001");
        Mockito.lenient().when(walletTransactionRepository.existsByTransactionCode("WT000000000001")).thenReturn(false);
    }

    @Nested
    @DisplayName(" khi NẠP tiền (credit) ")
    class Credit {

        @Test
        @DisplayName("cộng số dư và ghi ledger balanceBefore/balanceAfter đúng")
        void creditsBalance_andSavesLedgerWithBalances() {
            // when
            WalletTransaction saved = walletLedgerService.credit(USER_ID,
                    new BigDecimal("50000"), WalletTransactionType.DEPOSIT,
                    "DEPOSIT", 7L, "Nạp tiền", null);

            // then — số dư người dùng tăng
            assertThat(user.getBalance()).isEqualByComparingTo(new BigDecimal("150000.00"));

            // then — bản ghi ledger ghi đúng
            assertThat(saved.getDirection()).isEqualTo(WalletTransactionDirection.CREDIT);
            assertThat(saved.getType()).isEqualTo(WalletTransactionType.DEPOSIT);
            assertThat(saved.getAmount()).isEqualByComparingTo(new BigDecimal("50000.00"));
            assertThat(saved.getBalanceBefore()).isEqualByComparingTo(new BigDecimal("100000.00"));
            assertThat(saved.getBalanceAfter()).isEqualByComparingTo(new BigDecimal("150000.00"));
            assertThat(saved.getReferenceType()).isEqualTo("DEPOSIT");
            assertThat(saved.getReferenceId()).isEqualTo(7L);
            assertThat(saved.getTransactionCode()).startsWith("WT");

            verify(userAccountRepository).save(user);
            verify(userAccountRepository).findByIdForUpdate(USER_ID);
        }

        @Test
        @DisplayName("làm tròn amount theo scale 2 (HALF_UP)")
        void normalizesAmountToTwoDecimalPlaces() {
            // when
            WalletTransaction saved = walletLedgerService.credit(USER_ID,
                    new BigDecimal("100.005"), WalletTransactionType.BONUS, null, null, null, null);

            // then — 100.005 làm tròn lên 100.01
            assertThat(saved.getAmount()).isEqualByComparingTo(new BigDecimal("100.01"));
            assertThat(saved.getAmount()).hasScaleOf(2);
        }

        @ParameterizedTest(name = "[{index}] amount = {0} → từ chối")
        @ValueSource(strings = {"0", "-0.01", "-100000"})
        @NullSource
        @DisplayName("amount không hợp lệ (0 / âm / null) → từ chối, không ghi gì")
        void rejectsNonPositiveAmount(BigDecimal amount) {
            // when/then
            assertThatThrownBy(() -> walletLedgerService.credit(USER_ID, amount,
                    WalletTransactionType.DEPOSIT, null, null, null, null))
                    .isInstanceOf(IllegalArgumentException.class);

            verify(walletTransactionRepository, never()).save(any());
        }

        @Test
        @DisplayName("user không tồn tại → lỗi, không ghi sổ")
        void throws_whenUserNotFound() {
            // given
            given(userAccountRepository.findByIdForUpdate(999L)).willReturn(Optional.empty());

            // when/then
            assertThatThrownBy(() -> walletLedgerService.credit(999L, BigDecimal.ONE,
                    WalletTransactionType.DEPOSIT, null, null, null, null))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("999");

            verify(walletTransactionRepository, never()).save(any());
        }
    }

    @Nested
    @DisplayName(" khi TRỪ tiền (debit) ")
    class Debit {

        @Test
        @DisplayName("trừ số dư và ghi ledger balanceBefore/balanceAfter đúng")
        void debitsBalance_andSavesLedgerWithBalances() {
            // when
            WalletTransaction saved = walletLedgerService.debit(USER_ID,
                    new BigDecimal("30000"), WalletTransactionType.PURCHASE,
                    "ORDER", 9L, "Mua service", null);

            // then
            assertThat(user.getBalance()).isEqualByComparingTo(new BigDecimal("70000.00"));
            assertThat(saved.getDirection()).isEqualTo(WalletTransactionDirection.DEBIT);
            assertThat(saved.getBalanceBefore()).isEqualByComparingTo(new BigDecimal("100000.00"));
            assertThat(saved.getBalanceAfter()).isEqualByComparingTo(new BigDecimal("70000.00"));
        }

        @Test
        @DisplayName("thiếu tiền (balance sau < 0) → lỗi, không ghi sổ, không đổi số dư")
        void throwsInsufficientBalance_andChangesNothing() {
            // when/then
            assertThatThrownBy(() -> walletLedgerService.debit(USER_ID,
                    new BigDecimal("100000.01"), WalletTransactionType.PURCHASE, null, null, null, null))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("Insufficient");

            assertThat(user.getBalance()).isEqualByComparingTo(new BigDecimal("100000.00"));
            verify(walletTransactionRepository, never()).save(any());
        }

        @ParameterizedTest(name = "[{index}] type = {0}")
        @ValueSource(strings = {"DEPOSIT", "PURCHASE", "REFUND", "BONUS"})
        @DisplayName("ví bị đóng băng → chặn debit với loại giao dịch thường")
        void throwsForbidden_whenWalletFrozenAndTypeIsRegular(WalletTransactionType type) {
            // given
            user.freezeWallet("suspicious activity", 1L);

            // when/then
            assertThatThrownBy(() -> walletLedgerService.debit(USER_ID, BigDecimal.TEN,
                    type, null, null, null, null))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN))
                    .hasMessageContaining("WALLET_FROZEN");

            verify(walletTransactionRepository, never()).save(any());
        }

        @ParameterizedTest(name = "[{index}] type = {0} được phép khi ví frozen")
        @EnumSource(value = WalletTransactionType.class, names = {"ADMIN_ADJUST", "CORRECTION"})
        @DisplayName("ví bị đóng băng → vẫn cho debit ADMIN_ADJUST / CORRECTION")
        void allowsAdminAdjustment_whenWalletFrozen(WalletTransactionType type) {
            // given
            user.freezeWallet("suspicious activity", 1L);

            // when
            WalletTransaction saved = walletLedgerService.debit(USER_ID, BigDecimal.TEN,
                    type, null, null, null, 1L);

            // then
            assertThat(saved.getType()).isEqualTo(type);
            assertThat(user.getBalance()).isEqualByComparingTo(new BigDecimal("99990.00"));
        }

        @ParameterizedTest(name = "[{index}] amount = {0} → từ chối")
        @ValueSource(strings = {"0", "-1"})
        @NullSource
        @DisplayName("amount không hợp lệ → từ chối")
        void rejectsNonPositiveAmount(BigDecimal amount) {
            assertThatThrownBy(() -> walletLedgerService.debit(USER_ID, amount,
                    WalletTransactionType.PURCHASE, null, null, null, null))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Nested
    @DisplayName(" mã giao dịch ")
    class TransactionCode {

        @Test
        @DisplayName("trùng mã → sinh lại mã khác (vòng lặp uniqueness)")
        void regeneratesCode_whenCodeAlreadyExists() {
            // given — mã đầu tiên bị trùng, mã thứ hai chưa
            given(codeGenerator.generate("WT", 12))
                    .willReturn("WTDUP", "WTOK");
            given(walletTransactionRepository.existsByTransactionCode("WTDUP")).willReturn(true);
            given(walletTransactionRepository.existsByTransactionCode("WTOK")).willReturn(false);

            // when
            WalletTransaction saved = walletLedgerService.credit(USER_ID, BigDecimal.TEN,
                    WalletTransactionType.DEPOSIT, null, null, null, null);

            // then
            assertThat(saved.getTransactionCode()).isEqualTo("WTOK");
            ArgumentCaptor<WalletTransaction> captor = ArgumentCaptor.forClass(WalletTransaction.class);
            verify(walletTransactionRepository).save(captor.capture());
            assertThat(captor.getValue().getTransactionCode()).isEqualTo("WTOK");
        }
    }
}
