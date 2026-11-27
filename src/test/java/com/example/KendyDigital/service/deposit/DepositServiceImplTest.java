package com.example.KendyDigital.service.deposit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import com.example.KendyDigital.common.CodeGenerator;
import com.example.KendyDigital.config.BankProperties;
import com.example.KendyDigital.dto.deposit.request.CancelDepositRequest;
import com.example.KendyDigital.dto.deposit.request.CreateDepositRequest;
import com.example.KendyDigital.dto.deposit.response.DepositQrResponse;
import com.example.KendyDigital.dto.deposit.response.DepositResponse;
import com.example.KendyDigital.dto.deposit.response.DepositStatusResponse;
import com.example.KendyDigital.model.deposit.DepositRequest;
import com.example.KendyDigital.model.deposit.DepositStatus;
import com.example.KendyDigital.model.user.UserAccount;
import com.example.KendyDigital.model.user.UserStatus;
import com.example.KendyDigital.model.wallet.WalletTransaction;
import com.example.KendyDigital.repository.DepositRequestRepository;
import com.example.KendyDigital.repository.UserAccountRepository;
import com.example.KendyDigital.service.audit.AuditService;
import com.example.KendyDigital.service.deposit.impl.DepositServiceImpl;
import com.example.KendyDigital.testsupport.builder.DepositRequestBuilder;
import com.example.KendyDigital.testsupport.builder.UserAccountBuilder;

/**
 * Unit test vòng đời phiếu nạp tiền: tạo / tra cứu (IDOR) / huỷ.
 * <p>Mock ở ranh giới ngoài (repository, CodeGenerator, AuditService);
 * {@link BankProperties} dùng spy cấu hình cứng để kiểm soát tiền tố mã
 * và số phút hết hạn.</p>
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("DepositServiceImpl — vòng đời phiếu nạp tiền")
class DepositServiceImplTest {

    private static final Long USER_ID = 42L;
    private static final Long OTHER_USER_ID = 99L;
    private static final Long UNKNOWN_USER_ID = 404_001L;
    private static final Long DEPOSIT_ID = 10L;
    private static final int EXPIRY_MINUTES = 45;
    private static final String TRANSFER_PREFIX = "KD";
    private static final String ACCOUNT_NUMBER = "12345678";
    private static final String FIRST_CODE = "KDAB12345678";
    private static final String DUPLICATE_CODE = "KDDUPCODE01";
    private static final String SECOND_CODE = "KDXY98765432";
    private static final String UNKNOWN_CODE = "KDNOPE000000";
    private static final BigDecimal AMOUNT_50000 = new BigDecimal("50000");

    @Mock
    private DepositRequestRepository depositRequestRepository;
    @Mock
    private UserAccountRepository userAccountRepository;
    @Mock
    private CodeGenerator codeGenerator;
    @Mock
    private AuditService auditService;
    @Spy
    private BankProperties bankProperties = configuredBankProperties();

    @InjectMocks
    private DepositServiceImpl depositService;

    private static BankProperties configuredBankProperties() {
        BankProperties properties = new BankProperties();
        properties.setName("TestBank");
        properties.setAccountNumber(ACCOUNT_NUMBER);
        properties.setAccountOwner("KENDY TEST");
        properties.setDepositExpiryMinutes(EXPIRY_MINUTES);
        properties.setTransferPrefix(TRANSFER_PREFIX);
        return properties;
    }

    private UserAccount givenActiveUser() {
        UserAccount user = UserAccountBuilder.aUser().withId(USER_ID).build();
        given(userAccountRepository.findById(USER_ID)).willReturn(Optional.of(user));
        return user;
    }

    private void givenCodeGeneration() {
        given(codeGenerator.generate(TRANSFER_PREFIX, 10)).willReturn(FIRST_CODE);
        given(depositRequestRepository.existsByDepositCode(FIRST_CODE)).willReturn(false);
        given(depositRequestRepository.save(any())).willAnswer(invocation -> invocation.getArgument(0));
    }

    private DepositRequest givenDepositOwnedBy(UserAccount owner) {
        DepositRequest deposit = DepositRequestBuilder.aDeposit(owner)
                .withCode(FIRST_CODE)
                .withId(DEPOSIT_ID)
                .build();
        given(depositRequestRepository.findByDepositCode(FIRST_CODE)).willReturn(Optional.of(deposit));
        return deposit;
    }

    private DepositRequest givenCancellableDeposit(DepositRequest deposit) {
        given(depositRequestRepository.findByDepositCodeForUpdate(FIRST_CODE)).willReturn(Optional.of(deposit));
        return deposit;
    }

    @Nested
    @DisplayName(" khi tạo phiếu nạp tiền ")
    class CreateDeposit {

        @Test
        @DisplayName("lưu phiếu với mã sinh ra, nội dung CK = depositCode và thông tin ngân hàng từ BankProperties")
        void savesDeposit_withGeneratedCodeAndBankDetails() {
            // given
            UserAccount user = givenActiveUser();
            givenCodeGeneration();

            // when
            DepositRequest saved = depositService.createDepositForAmount(USER_ID, AMOUNT_50000);

            // then
            verify(depositRequestRepository).save(any());
            assertThat(saved.getDepositCode()).isEqualTo(FIRST_CODE);
            assertThat(saved.getTransferContent()).isEqualTo(FIRST_CODE);
            assertThat(saved.getUser()).isSameAs(user);
            assertThat(saved.getAmount()).isEqualByComparingTo(new BigDecimal("50000.00"));
            assertThat(saved.getAmount()).hasScaleOf(2);
            assertThat(saved.getBankName()).isEqualTo("TestBank");
            assertThat(saved.getBankAccount()).isEqualTo(ACCOUNT_NUMBER);
            assertThat(saved.getBankOwner()).isEqualTo("KENDY TEST");
            assertThat(saved.getStatus()).isEqualTo(DepositStatus.PENDING);
            verify(codeGenerator).generate(TRANSFER_PREFIX, 10);
        }

        @Test
        @DisplayName("expiredAt = thời điểm tạo + depositExpiryMinutes phút (đọc từ BankProperties)")
        void setsExpiredAt_fromConfiguredExpiryMinutes() {
            // given
            givenActiveUser();
            givenCodeGeneration();
            Instant before = Instant.now();

            // when
            DepositRequest saved = depositService.createDepositForAmount(USER_ID, AMOUNT_50000);
            Instant after = Instant.now();

            // then — expiredAt nằm trong khoảng [before + 45', after + 45']
            assertThat(saved.getExpiredAt()).isBetween(
                    before.plus(Duration.ofMinutes(EXPIRY_MINUTES)),
                    after.plus(Duration.ofMinutes(EXPIRY_MINUTES)));
        }

        @ParameterizedTest(name = "[{index}] amount = {0} → 400")
        @CsvSource({
                "0",
                "-50000",
                "999.99",
                "999.994"
        })
        @DisplayName("amount < 1.000đ (sau làm tròn) → ResponseStatusException 400, không lưu gì")
        void rejectsAmountBelowMinimum(BigDecimal amount) {
            // given
            givenActiveUser();

            // when/then
            assertThatThrownBy(() -> depositService.createDepositForAmount(USER_ID, amount))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST))
                    .hasMessageContaining("at least 1,000 VND");

            verifyNoInteractions(depositRequestRepository);
        }

        @Test
        @DisplayName("999.995 làm tròn HALF_UP lên đúng 1.000,00đ → được chấp nhận (so sánh sau khi làm tròn)")
        void acceptsAmount_whenRoundingUpReachesMinimum() {
            // given
            givenActiveUser();
            givenCodeGeneration();

            // when
            DepositRequest saved = depositService.createDepositForAmount(USER_ID, new BigDecimal("999.995"));

            // then
            assertThat(saved.getAmount()).isEqualByComparingTo(new BigDecimal("1000.00"));
        }

        @Test
        @DisplayName("amount làm tròn scale 2 (HALF_UP): 50000.005 → 50000.01")
        void roundsAmountToTwoDecimals_halfUp() {
            // given
            givenActiveUser();
            givenCodeGeneration();

            // when
            DepositRequest saved = depositService.createDepositForAmount(USER_ID, new BigDecimal("50000.005"));

            // then
            assertThat(saved.getAmount()).isEqualByComparingTo(new BigDecimal("50000.01"));
            assertThat(saved.getAmount()).hasScaleOf(2);
        }

        @Test
        @DisplayName("user không tồn tại → 404, không sinh mã")
        void throws404_whenUserNotFound() {
            // given
            given(userAccountRepository.findById(UNKNOWN_USER_ID)).willReturn(Optional.empty());

            // when/then
            assertThatThrownBy(() -> depositService.createDepositForAmount(UNKNOWN_USER_ID, AMOUNT_50000))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND))
                    .hasMessageContaining("User not found");

            verifyNoInteractions(codeGenerator, depositRequestRepository);
        }

        @ParameterizedTest(name = "[{index}] status = {0} → 403")
        @EnumSource(value = UserStatus.class, names = {"LOCKED", "PENDING_VERIFY", "DELETED"})
        @DisplayName("user không ở trạng thái ACTIVE (LOCKED/PENDING_VERIFY/DELETED) → 403")
        void throws403_whenUserNotActive(UserStatus status) {
            // given
            UserAccount inactiveUser = UserAccountBuilder.aUser().withId(USER_ID).withStatus(status).build();
            given(userAccountRepository.findById(USER_ID)).willReturn(Optional.of(inactiveUser));

            // when/then
            assertThatThrownBy(() -> depositService.createDepositForAmount(USER_ID, AMOUNT_50000))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN))
                    .hasMessageContaining("not active");

            verifyNoInteractions(depositRequestRepository);
        }

        @Test
        @DisplayName("mã sinh ra bị trùng → sinh lại mã khác cho tới khi unique")
        void regeneratesCode_whenGeneratedCodeAlreadyExists() {
            // given
            givenActiveUser();
            given(codeGenerator.generate(TRANSFER_PREFIX, 10)).willReturn(DUPLICATE_CODE, SECOND_CODE);
            given(depositRequestRepository.existsByDepositCode(DUPLICATE_CODE)).willReturn(true);
            given(depositRequestRepository.existsByDepositCode(SECOND_CODE)).willReturn(false);
            given(depositRequestRepository.save(any())).willAnswer(invocation -> invocation.getArgument(0));

            // when
            DepositRequest saved = depositService.createDepositForAmount(USER_ID, AMOUNT_50000);

            // then
            assertThat(saved.getDepositCode()).isEqualTo(SECOND_CODE);
        }

        @Test
        @DisplayName("createDeposit trả về DepositResponse đầy đủ cho người dùng")
        void createDeposit_returnsFullResponse() {
            // given
            givenActiveUser();
            givenCodeGeneration();

            // when
            DepositResponse response = depositService.createDeposit(USER_ID,
                    new CreateDepositRequest(AMOUNT_50000));

            // then
            assertThat(response.depositCode()).isEqualTo(FIRST_CODE);
            assertThat(response.transferContent()).isEqualTo(FIRST_CODE);
            assertThat(response.amount()).isEqualByComparingTo(new BigDecimal("50000.00"));
            assertThat(response.bankName()).isEqualTo("TestBank");
            assertThat(response.bankAccount()).isEqualTo(ACCOUNT_NUMBER);
            assertThat(response.bankOwner()).isEqualTo("KENDY TEST");
            assertThat(response.status()).isEqualTo(DepositStatus.PENDING);
            assertThat(response.expiredAt()).isNotNull();
            assertThat(response.id()).isNotNull();
        }
    }

    @Nested
    @DisplayName(" khi tra cứu phiếu (IDOR) ")
    class ReadDeposit {

        @Test
        @DisplayName("chủ phiếu xem được phiếu của chính mình")
        void getDeposit_returnsResponse_forOwner() {
            // given
            UserAccount owner = UserAccountBuilder.aUser().withId(USER_ID).build();
            givenDepositOwnedBy(owner);

            // when
            DepositResponse response = depositService.getDepositForUser(USER_ID, FIRST_CODE);

            // then
            assertThat(response.depositCode()).isEqualTo(FIRST_CODE);
        }

        @Test
        @DisplayName("IDOR: phiếu của user khác → 404 (getDepositForUser)")
        void getDeposit_returns404_forOtherUsersDeposit() {
            // given
            UserAccount owner = UserAccountBuilder.aUser().withId(USER_ID).build();
            givenDepositOwnedBy(owner);

            // when/then
            assertThatThrownBy(() -> depositService.getDepositForUser(OTHER_USER_ID, FIRST_CODE))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND))
                    .hasMessageContaining("Deposit not found");
        }

        @Test
        @DisplayName("depositCode không tồn tại → 404 (getDepositForUser)")
        void getDeposit_returns404_whenCodeUnknown() {
            // given
            given(depositRequestRepository.findByDepositCode(UNKNOWN_CODE)).willReturn(Optional.empty());

            // when/then
            assertThatThrownBy(() -> depositService.getDepositForUser(USER_ID, UNKNOWN_CODE))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND))
                    .hasMessageContaining("Deposit not found");
        }

        @Test
        @DisplayName("statusForUser trả về snapshot trạng thái + thời gian hết hạn + serverTime")
        void statusForUser_returnsStatusSnapshot() {
            // given
            UserAccount owner = UserAccountBuilder.aUser().withId(USER_ID).build();
            DepositRequest deposit = givenDepositOwnedBy(owner);

            // when
            DepositStatusResponse response = depositService.statusForUser(USER_ID, FIRST_CODE);

            // then
            assertThat(response.depositCode()).isEqualTo(FIRST_CODE);
            assertThat(response.status()).isEqualTo(DepositStatus.PENDING);
            assertThat(response.expiredAt()).isEqualTo(deposit.getExpiredAt());
            assertThat(response.completedAt()).isNull();
            assertThat(response.serverTime()).isNotNull();
        }

        @Test
        @DisplayName("IDOR: statusForUser của user khác → 404")
        void statusForUser_returns404_forOtherUsersDeposit() {
            // given
            UserAccount owner = UserAccountBuilder.aUser().withId(USER_ID).build();
            givenDepositOwnedBy(owner);

            // when/then
            assertThatThrownBy(() -> depositService.statusForUser(OTHER_USER_ID, FIRST_CODE))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        }

        @Test
        @DisplayName("qrForUser trả về payload VietQR theo thông tin ngân hàng của phiếu")
        void qrForUser_returnsQrPayload() {
            // given
            UserAccount owner = UserAccountBuilder.aUser().withId(USER_ID).build();
            DepositRequest deposit = givenDepositOwnedBy(owner);

            // when
            DepositQrResponse qr = depositService.qrForUser(USER_ID, FIRST_CODE);

            // then
            assertThat(qr.depositCode()).isEqualTo(FIRST_CODE);
            assertThat(qr.transferContent()).isEqualTo(deposit.getTransferContent());
            assertThat(qr.qrPayload()).contains("bank=TestBank", "account=" + ACCOUNT_NUMBER);
            assertThat(qr.qrImageUrl()).contains("img.vietqr.io");
        }

        @Test
        @DisplayName("IDOR: qrForUser của user khác → 404")
        void qrForUser_returns404_forOtherUsersDeposit() {
            // given
            UserAccount owner = UserAccountBuilder.aUser().withId(USER_ID).build();
            givenDepositOwnedBy(owner);

            // when/then
            assertThatThrownBy(() -> depositService.qrForUser(OTHER_USER_ID, FIRST_CODE))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        }

        @Test
        @DisplayName("listByUser: status null → query tất cả, có status → query có lọc")
        void listByUser_routesToCorrectRepositoryQuery() {
            // given
            given(depositRequestRepository.findAllByUser_IdOrderByCreatedAtDesc(eq(USER_ID), any()))
                    .willReturn(List.of());
            given(depositRequestRepository.findAllByUser_IdAndStatusOrderByCreatedAtDesc(
                    eq(USER_ID), eq(DepositStatus.PENDING), any())).willReturn(List.of());

            // when
            assertThat(depositService.listByUser(USER_ID, null)).isEmpty();
            assertThat(depositService.listByUser(USER_ID, DepositStatus.PENDING)).isEmpty();

            // then
            verify(depositRequestRepository).findAllByUser_IdOrderByCreatedAtDesc(eq(USER_ID), any());
            verify(depositRequestRepository).findAllByUser_IdAndStatusOrderByCreatedAtDesc(
                    eq(USER_ID), eq(DepositStatus.PENDING), any());
        }

        @Test
        @DisplayName("listByUser: page < 0 → 0 và size > 200 → 200 (clamp)")
        void listByUser_clampsPaginationBounds() {
            // given
            given(depositRequestRepository.findAllByUser_IdOrderByCreatedAtDesc(eq(USER_ID), any()))
                    .willReturn(List.of());

            // when
            depositService.listByUser(USER_ID, null, -5, 999);

            // then
            ArgumentCaptor<Pageable> pageableCaptor = ArgumentCaptor.forClass(Pageable.class);
            verify(depositRequestRepository).findAllByUser_IdOrderByCreatedAtDesc(eq(USER_ID), pageableCaptor.capture());
            assertThat(pageableCaptor.getValue().getPageNumber()).isZero();
            assertThat(pageableCaptor.getValue().getPageSize()).isEqualTo(200);
        }
    }

    @Nested
    @DisplayName(" khi huỷ phiếu nạp tiền ")
    class CancelDeposit {

        @Test
        @DisplayName("huỷ phiếu PENDING → CANCELLED, khoá bi quan qua findByDepositCodeForUpdate, ghi audit kèm lý do đã trim")
        void cancelsPendingDeposit_withLockAndAudit() {
            // given
            UserAccount owner = UserAccountBuilder.aUser().withId(USER_ID).build();
            DepositRequest deposit = DepositRequestBuilder.aDeposit(owner)
                    .withCode(FIRST_CODE)
                    .withId(DEPOSIT_ID)
                    .build();
            givenCancellableDeposit(deposit);

            // when
            DepositResponse response = depositService.cancelForUser(USER_ID, FIRST_CODE,
                    new CancelDepositRequest("  doi y  "));

            // then — huỷ thành công, đúng cơ chế lock
            assertThat(response.status()).isEqualTo(DepositStatus.CANCELLED);
            verify(depositRequestRepository).findByDepositCodeForUpdate(FIRST_CODE);
            verify(auditService).recordSystem(eq("DEPOSIT_CANCELLED_BY_USER"), eq("DEPOSIT_REQUEST"),
                    eq(DEPOSIT_ID), eq("userId=" + USER_ID + ",reason=doi y"));
        }

        @Test
        @DisplayName("phiếu COMPLETED → 409, không được huỷ")
        void refusesCancel_whenDepositCompleted() {
            // given
            UserAccount owner = UserAccountBuilder.aUser().withId(USER_ID).build();
            DepositRequest deposit = DepositRequestBuilder.aDeposit(owner)
                    .withCode(FIRST_CODE)
                    .withStatus(DepositStatus.COMPLETED)
                    .build();
            givenCancellableDeposit(deposit);

            // when/then
            assertThatThrownBy(() -> depositService.cancelForUser(USER_ID, FIRST_CODE,
                    new CancelDepositRequest("doi y")))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
                    .hasMessageContaining("Completed deposit cannot be cancelled");

            verify(auditService, never()).recordSystem(any(), any(), any(), any());
        }

        @Test
        @DisplayName("phiếu PENDING nhưng đã gắn giao dịch ví → 409 (chống huỷ sau khi đã cộng tiền)")
        void refusesCancel_whenWalletTransactionAlreadyLinked() {
            // given
            UserAccount owner = UserAccountBuilder.aUser().withId(USER_ID).build();
            DepositRequest deposit = DepositRequestBuilder.aDeposit(owner)
                    .withCode(FIRST_CODE)
                    .withStatus(DepositStatus.PENDING)
                    .build();
            ReflectionTestUtils.setField(deposit, "walletTransaction", org.mockito.Mockito.mock(WalletTransaction.class));
            givenCancellableDeposit(deposit);

            // when/then
            assertThatThrownBy(() -> depositService.cancelForUser(USER_ID, FIRST_CODE,
                    new CancelDepositRequest("doi y")))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
                    .hasMessageContaining("Completed deposit cannot be cancelled");
        }

        @Test
        @DisplayName("phiếu MANUAL_REVIEW → 409, không tự huỷ")
        void refusesCancel_whenUnderManualReview() {
            // given
            UserAccount owner = UserAccountBuilder.aUser().withId(USER_ID).build();
            DepositRequest deposit = DepositRequestBuilder.aDeposit(owner)
                    .withCode(FIRST_CODE)
                    .withStatus(DepositStatus.MANUAL_REVIEW)
                    .build();
            givenCancellableDeposit(deposit);

            // when/then
            assertThatThrownBy(() -> depositService.cancelForUser(USER_ID, FIRST_CODE,
                    new CancelDepositRequest("doi y")))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
                    .hasMessageContaining("manual review");

            verify(auditService, never()).recordSystem(any(), any(), any(), any());
        }

        @Test
        @DisplayName("phiếu đã CANCELLED → giữ nguyên trạng thái, không ghi audit lần hai (idempotent)")
        void keepsCancelledDeposit_withoutAuditingAgain() {
            // given
            UserAccount owner = UserAccountBuilder.aUser().withId(USER_ID).build();
            DepositRequest deposit = DepositRequestBuilder.aDeposit(owner)
                    .withCode(FIRST_CODE)
                    .withStatus(DepositStatus.CANCELLED)
                    .build();
            givenCancellableDeposit(deposit);

            // when
            DepositResponse response = depositService.cancelForUser(USER_ID, FIRST_CODE,
                    new CancelDepositRequest("doi y lan hai"));

            // then
            assertThat(response.status()).isEqualTo(DepositStatus.CANCELLED);
            verifyNoInteractions(auditService);
        }

        @Test
        @DisplayName("request null (lý do bỏ trống) → vẫn huỷ được, metadata reason=null")
        void cancels_withNullRequest_andWritesNullReason() {
            // given
            UserAccount owner = UserAccountBuilder.aUser().withId(USER_ID).build();
            DepositRequest deposit = DepositRequestBuilder.aDeposit(owner)
                    .withCode(FIRST_CODE)
                    .withId(DEPOSIT_ID)
                    .build();
            givenCancellableDeposit(deposit);

            // when
            DepositResponse response = depositService.cancelForUser(USER_ID, FIRST_CODE, null);

            // then
            assertThat(response.status()).isEqualTo(DepositStatus.CANCELLED);
            verify(auditService).recordSystem(eq("DEPOSIT_CANCELLED_BY_USER"), eq("DEPOSIT_REQUEST"),
                    eq(DEPOSIT_ID), eq("userId=" + USER_ID + ",reason=null"));
        }

        @Test
        @DisplayName("IDOR: không huỷ được phiếu của user khác → 404")
        void cancel_returns404_forOtherUsersDeposit() {
            // given
            UserAccount owner = UserAccountBuilder.aUser().withId(USER_ID).build();
            DepositRequest deposit = DepositRequestBuilder.aDeposit(owner)
                    .withCode(FIRST_CODE)
                    .build();
            givenCancellableDeposit(deposit);

            // when/then
            assertThatThrownBy(() -> depositService.cancelForUser(OTHER_USER_ID, FIRST_CODE,
                    new CancelDepositRequest("doi y")))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND))
                    .hasMessageContaining("Deposit not found");

            verify(auditService, never()).recordSystem(any(), any(), any(), any());
        }

        @Test
        @DisplayName("depositCode không tồn tại khi huỷ → 404")
        void cancel_returns404_whenCodeUnknown() {
            // given
            given(depositRequestRepository.findByDepositCodeForUpdate(UNKNOWN_CODE)).willReturn(Optional.empty());

            // when/then
            assertThatThrownBy(() -> depositService.cancelForUser(USER_ID, UNKNOWN_CODE,
                    new CancelDepositRequest("doi y")))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND))
                    .hasMessageContaining("Deposit not found");
        }
    }
}
