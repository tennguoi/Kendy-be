package com.example.KendyDigital.service.wallet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import com.example.KendyDigital.dto.wallet.response.WalletSummaryResponse;
import com.example.KendyDigital.dto.wallet.response.WalletTransactionResponse;
import com.example.KendyDigital.model.user.UserAccount;
import com.example.KendyDigital.model.wallet.WalletTransaction;
import com.example.KendyDigital.model.wallet.WalletTransactionDirection;
import com.example.KendyDigital.model.wallet.WalletTransactionType;
import com.example.KendyDigital.repository.UserAccountRepository;
import com.example.KendyDigital.repository.WalletTransactionRepository;
import com.example.KendyDigital.service.wallet.impl.WalletServiceImpl;
import com.example.KendyDigital.testsupport.builder.UserAccountBuilder;

/**
 * Unit test đọc ví / lịch sử giao dịch (phía user).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("WalletServiceImpl — đọc ví và lịch sử giao dịch")
class WalletServiceImplTest {

    private static final Long USER_ID = 42L;

    @Mock
    private UserAccountRepository userAccountRepository;
    @Mock
    private WalletTransactionRepository walletTransactionRepository;

    @InjectMocks
    private WalletServiceImpl walletService;

    private UserAccount user;

    @BeforeEach
    void setUp() {
        user = UserAccountBuilder.aUser().withId(USER_ID).withBalance(250_000).build();
    }

    private WalletTransaction transaction(UserAccount owner, WalletTransactionType type,
            WalletTransactionDirection direction, long amount) {
        return new WalletTransaction("WT000000000001", owner, type, direction,
                BigDecimal.valueOf(amount).setScale(2), BigDecimal.ZERO, BigDecimal.valueOf(amount),
                null, null, null, null);
    }

    @Nested
    @DisplayName(" lấy tổng quan ví (getWallet) ")
    class GetWallet {

        @Test
        @DisplayName("trả về publicId + số dư + danh sách giao dịch gần nhất")
        void returnsBalanceAndTransactions() {
            // given
            given(userAccountRepository.findById(USER_ID)).willReturn(Optional.of(user));
            given(walletTransactionRepository.findAllByUser_IdOrderByCreatedAtDesc(
                    org.mockito.ArgumentMatchers.eq(USER_ID), any(Pageable.class)))
                    .willReturn(List.of(transaction(user, WalletTransactionType.DEPOSIT,
                            WalletTransactionDirection.CREDIT, 250_000)));

            // when
            WalletSummaryResponse summary = walletService.getWallet(USER_ID);

            // then
            assertThat(summary.balance()).isEqualByComparingTo(new BigDecimal("250000.00"));
            assertThat(summary.recentTransactions()).hasSize(1);
            assertThat(summary.recentTransactions().get(0).type()).isEqualTo(WalletTransactionType.DEPOSIT);
        }

        @Test
        @DisplayName("user không tồn tại → 404")
        void throws404_whenUserNotFound() {
            // given
            given(userAccountRepository.findById(USER_ID)).willReturn(Optional.empty());

            // when/then
            assertThatThrownBy(() -> walletService.getWallet(USER_ID))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        }
    }

    @Nested
    @DisplayName(" lọc lịch sử giao dịch (listTransactions) ")
    class ListTransactions {

        @Test
        @DisplayName("không lọc → gọi repo theo user, sắp xếp mới nhất trước")
        void listsAll_whenNoFilter() {
            given(walletTransactionRepository.findAllByUser_IdOrderByCreatedAtDesc(
                    org.mockito.ArgumentMatchers.eq(USER_ID), any(Pageable.class))).willReturn(List.of());

            walletService.listTransactions(USER_ID, null, null);

            verify(walletTransactionRepository).findAllByUser_IdOrderByCreatedAtDesc(
                    org.mockito.ArgumentMatchers.eq(USER_ID), any(Pageable.class));
        }

        @Test
        @DisplayName("lọc theo cả type + direction → gọi đúng phương thức kết hợp")
        void filtersByTypeAndDirection() {
            given(walletTransactionRepository.findAllByUser_IdAndTypeAndDirectionOrderByCreatedAtDesc(
                    org.mockito.ArgumentMatchers.eq(USER_ID),
                    org.mockito.ArgumentMatchers.eq(WalletTransactionType.DEPOSIT),
                    org.mockito.ArgumentMatchers.eq(WalletTransactionDirection.CREDIT),
                    any(Pageable.class))).willReturn(List.of());

            walletService.listTransactions(USER_ID, WalletTransactionType.DEPOSIT,
                    WalletTransactionDirection.CREDIT);

            verify(walletTransactionRepository).findAllByUser_IdAndTypeAndDirectionOrderByCreatedAtDesc(
                    org.mockito.ArgumentMatchers.eq(USER_ID),
                    org.mockito.ArgumentMatchers.eq(WalletTransactionType.DEPOSIT),
                    org.mockito.ArgumentMatchers.eq(WalletTransactionDirection.CREDIT),
                    any(Pageable.class));
        }

        @Test
        @DisplayName("page size vượt 200 bị kẹp xuống 200, page âm về 0")
        void clampsPageSizeTo200_andPageToZero() {
            given(walletTransactionRepository.findAllByUser_IdOrderByCreatedAtDesc(
                    org.mockito.ArgumentMatchers.eq(USER_ID), any(Pageable.class))).willReturn(List.of());

            walletService.listTransactions(USER_ID, null, null, -5, 10_000);

            ArgumentCaptor<Pageable> captor = ArgumentCaptor.forClass(Pageable.class);
            verify(walletTransactionRepository).findAllByUser_IdOrderByCreatedAtDesc(
                    org.mockito.ArgumentMatchers.eq(USER_ID), captor.capture());
            PageRequest used = (PageRequest) captor.getValue();
            assertThat(used.getPageNumber()).isZero();
            assertThat(used.getPageSize()).isEqualTo(200);
        }

        @Test
        @DisplayName("page size dưới 1 được nâng lên 1")
        void raisesPageSizeToMinimum1() {
            given(walletTransactionRepository.findAllByUser_IdOrderByCreatedAtDesc(
                    org.mockito.ArgumentMatchers.eq(USER_ID), any(Pageable.class))).willReturn(List.of());

            walletService.listTransactions(USER_ID, null, null, 0, 0);

            ArgumentCaptor<Pageable> captor = ArgumentCaptor.forClass(Pageable.class);
            verify(walletTransactionRepository).findAllByUser_IdOrderByCreatedAtDesc(
                    org.mockito.ArgumentMatchers.eq(USER_ID), captor.capture());
            assertThat(((PageRequest) captor.getValue()).getPageSize()).isEqualTo(1);
        }
    }

    @Nested
    @DisplayName(" xem 1 giao dịch (getTransaction) ")
    class GetTransaction {

        @Test
        @DisplayName("giao dịch của chính mình → trả về đầy đủ thông tin")
        void returnsTransaction_forOwner() {
            // given
            UUID publicId = UUID.randomUUID();
            WalletTransaction tx = transaction(user, WalletTransactionType.PURCHASE,
                    WalletTransactionDirection.DEBIT, 50_000);
            given(walletTransactionRepository.findByPublicId(publicId)).willReturn(Optional.of(tx));

            // when
            WalletTransactionResponse response = walletService.getTransaction(USER_ID, publicId);

            // then
            assertThat(response.amount()).isEqualByComparingTo(new BigDecimal("50000.00"));
            assertThat(response.direction()).isEqualTo(WalletTransactionDirection.DEBIT);
        }

        @Test
        @DisplayName("IDOR — giao dịch của user khác → 404 (không tiết lộ tồn tại)")
        void throws404_whenTransactionBelongsToOtherUser() {
            // given
            UserAccount otherUser = UserAccountBuilder.aUser().withId(999L).build();
            UUID publicId = UUID.randomUUID();
            WalletTransaction tx = transaction(otherUser, WalletTransactionType.PURCHASE,
                    WalletTransactionDirection.DEBIT, 50_000);
            given(walletTransactionRepository.findByPublicId(publicId)).willReturn(Optional.of(tx));

            // when/then
            assertThatThrownBy(() -> walletService.getTransaction(USER_ID, publicId))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        }

        @Test
        @DisplayName("id không tồn tại → 404, không truy vấn user")
        void throws404_whenTransactionNotFound() {
            // given
            UUID publicId = UUID.randomUUID();
            given(walletTransactionRepository.findByPublicId(publicId)).willReturn(Optional.empty());

            // when/then
            assertThatThrownBy(() -> walletService.getTransaction(USER_ID, publicId))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
            verifyNoInteractions(userAccountRepository);
        }
    }
}
