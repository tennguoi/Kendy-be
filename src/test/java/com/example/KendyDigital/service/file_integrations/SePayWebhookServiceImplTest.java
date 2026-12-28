package com.example.KendyDigital.service.file_integrations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import com.example.KendyDigital.config.BankProperties;
import com.example.KendyDigital.dto.webhook.request.SePayWebhookPayload;
import com.example.KendyDigital.model.bank.BankTransaction;
import com.example.KendyDigital.model.deposit.DepositRequest;
import com.example.KendyDigital.model.deposit.DepositStatus;
import com.example.KendyDigital.model.user.UserAccount;
import com.example.KendyDigital.model.wallet.WalletTransaction;
import com.example.KendyDigital.model.wallet.WalletTransactionType;
import com.example.KendyDigital.repository.BankTransactionInserter;
import com.example.KendyDigital.repository.BankTransactionRepository;
import com.example.KendyDigital.repository.DepositRequestRepository;
import com.example.KendyDigital.repository.UserAccountRepository;
import com.example.KendyDigital.service.audit.AuditService;
import com.example.KendyDigital.service.bank.DepositCodeExtractor;
import com.example.KendyDigital.service.checkout.CheckoutService;
import com.example.KendyDigital.service.file_integrations.impl.SePayWebhookServiceImpl;
import com.example.KendyDigital.service.notification.DiscordBotService;
import com.example.KendyDigital.service.notification.UserNotificationService;
import com.example.KendyDigital.service.wallet.WalletLedgerService;
import com.example.KendyDigital.testsupport.builder.DepositRequestBuilder;
import com.example.KendyDigital.testsupport.builder.UserAccountBuilder;

/**
 * Unit test luồng tiền vào ví qua webhook SePay.
 * <p>Idempotency theo mã giao dịch (insert trượt unique constraint), match
 * amount/depositCode, guard deposit hết hạn/đã huỷ. {@link DepositCodeExtractor}
 * và {@link BankProperties} dùng spy đối tượng thật (hàm thuần, vô hại).</p>
 * <p>Hành vi thật đã kiểm chứng (đọc {@code SePayWebhookServiceImpl.extractDepositCode}):
 * tầng pre-filter chỉ nhận code khi {@code findByDepositCode} trả về deposit ĐANG
 * PENDING — deposit không tồn tại / COMPLETED / CANCELLED đều rơi vào
 * manualReview("Deposit code not found in transfer content") và KHÔNG BAO GIỜ
 * chạm tới khoá {@code findByDepositCodeForUpdate}.</p>
 * <p>Lưu ý: HMAC + verifyApiKey (MessageDigest.isEqual) thuộc
 * {@code SePayWebhookController}, KHÔNG thuộc service này — không test ở đây.</p>
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("SePayWebhookServiceImpl — tiền vào ví qua webhook SePay")
class SePayWebhookServiceImplTest {

    private static final Long USER_ID = 42L;
    private static final Long DEPOSIT_ID = 10L;
    private static final Long BANK_TX_ID = 9L;
    private static final Long WALLET_TX_ID = 77L;
    private static final String ACCOUNT_NUMBER = "970422888888";
    private static final String DEPOSIT_CODE = "KDAB12345678";
    private static final BigDecimal DEPOSIT_AMOUNT = new BigDecimal("100000.00");
    private static final BigDecimal PAYLOAD_AMOUNT = new BigDecimal("100000");

    @Mock
    private BankTransactionInserter bankTransactionInserter;
    @Mock
    private BankTransactionRepository bankTransactionRepository;
    @Mock
    private DepositRequestRepository depositRequestRepository;
    @Mock
    private UserAccountRepository userAccountRepository;
    @Mock
    private WalletLedgerService walletLedgerService;
    @Mock
    private AuditService auditService;
    @Mock
    private UserNotificationService userNotificationService;
    @Mock
    private CheckoutService checkoutService;
    @Mock
    private DiscordBotService discordBotService;
    @Spy
    private BankProperties bankProperties = webhookBankProperties();
    @Spy
    private DepositCodeExtractor depositCodeExtractor = new DepositCodeExtractor(webhookBankProperties());

    @InjectMocks
    private SePayWebhookServiceImpl sePayWebhookService;

    /** Mock kỹ thuật (entity không có constructor public) — tạo per-test. */
    private BankTransaction bankTransaction;
    private WalletTransaction walletTransaction;

    private static BankProperties webhookBankProperties() {
        BankProperties properties = new BankProperties();
        properties.setAccountNumber(ACCOUNT_NUMBER);
        properties.setTransferPrefix("KD");
        return properties;
    }

    private SePayWebhookPayload payload(String content, BigDecimal transferAmount, String transferType) {
        return new SePayWebhookPayload(501L, "ACB", "2026-11-27T10:00:00Z",
                ACCOUNT_NUMBER, ACCOUNT_NUMBER, null, content, transferType, null,
                transferAmount, new BigDecimal("250000"),
                "FT" + UUID.randomUUID().toString().substring(0, 8));
    }

    private DepositRequest pendingDeposit(UserAccount owner) {
        return DepositRequestBuilder.aDeposit(owner)
                .withCode(DEPOSIT_CODE)
                .withAmount(DEPOSIT_AMOUNT)
                .withId(DEPOSIT_ID)
                .expiringIn(Duration.ofMinutes(10))
                .build();
    }

    private UserAccount owner() {
        return UserAccountBuilder.aUser().withId(USER_ID).withName("Nguyen Van A").build();
    }

    private void givenInsertCreatesTransaction() {
        bankTransaction = mock(BankTransaction.class);
        walletTransaction = mock(WalletTransaction.class);
        given(bankTransactionInserter.insertNew(any(), any(), any(), any())).willReturn(Optional.of(BANK_TX_ID));
        given(bankTransactionRepository.findById(BANK_TX_ID)).willReturn(Optional.of(bankTransaction));
    }

    private void givenDepositCodeMatched(DepositRequest deposit) {
        given(depositRequestRepository.findByDepositCode(deposit.getDepositCode())).willReturn(Optional.of(deposit));
        given(depositRequestRepository.findByDepositCodeForUpdate(deposit.getDepositCode())).willReturn(Optional.of(deposit));
    }

    private void givenWalletCreditAvailable(UserAccount user) {
        given(userAccountRepository.findByIdForUpdate(USER_ID)).willReturn(Optional.of(user));
        given(walletLedgerService.credit(any(), any(), any(), any(), any(), any(), any()))
                .willReturn(walletTransaction);
    }

    @Nested
    @DisplayName(" khi kiểm tra payload (validate) ")
    class ValidatePayload {

        @ParameterizedTest(name = "[{index}] transferAmount = {0} → 400")
        @NullSource
        @ValueSource(strings = {"0", "-1", "-0.01"})
        @DisplayName("transferAmount null hoặc <= 0 → 400, không ghi giao dịch ngân hàng")
        void rejectsNonPositiveTransferAmount(BigDecimal transferAmount) {
            // given
            SePayWebhookPayload payload = payload("NAP TIEN " + DEPOSIT_CODE, transferAmount, "IN");

            // when/then
            assertThatThrownBy(() -> sePayWebhookService.process(payload, "{}"))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST))
                    .hasMessageContaining("greater than zero");

            verifyNoInteractions(bankTransactionInserter);
        }

        @Test
        @DisplayName("thiếu cả referenceCode và id → 400")
        void rejectsPayload_withoutReferenceCodeAndId() {
            // given — id null và referenceCode null
            SePayWebhookPayload payload = new SePayWebhookPayload(null, "ACB", null,
                    ACCOUNT_NUMBER, ACCOUNT_NUMBER, null, "NAP TIEN " + DEPOSIT_CODE, "IN", null,
                    PAYLOAD_AMOUNT, null, null);

            // when/then
            assertThatThrownBy(() -> sePayWebhookService.process(payload, "{}"))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST))
                    .hasMessageContaining("referenceCode or id is required");

            verifyNoInteractions(bankTransactionInserter);
        }

        @Test
        @DisplayName("id null nhưng có referenceCode → được chấp nhận, ghi giao dịch ngân hàng")
        void acceptsPayload_withReferenceCodeOnly() {
            // given
            SePayWebhookPayload payload = new SePayWebhookPayload(null, "ACB", null,
                    ACCOUNT_NUMBER, ACCOUNT_NUMBER, null, "NAP TIEN " + DEPOSIT_CODE, "IN", null,
                    PAYLOAD_AMOUNT, null, "FT22110001");
            given(bankTransactionInserter.insertNew(any(), any(), any(), any())).willReturn(Optional.empty());

            // when
            sePayWebhookService.process(payload, "{}");

            // then — đi qua bước validate, tới được bước ghi giao dịch ngân hàng
            verify(bankTransactionInserter).insertNew(any(), any(), any(), any());
        }

        @Test
        @DisplayName("tài khoản nhận không khớp cấu hình (cả accountNumber lẫn subAccount) → 400")
        void rejectsPayload_whenReceivingAccountMismatch() {
            // given
            SePayWebhookPayload payload = new SePayWebhookPayload(501L, "ACB", null,
                    "1111222333", "5555777", null, "NAP TIEN " + DEPOSIT_CODE, "IN", null,
                    PAYLOAD_AMOUNT, null, "FT22110002");

            // when/then
            assertThatThrownBy(() -> sePayWebhookService.process(payload, "{}"))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST))
                    .hasMessageContaining("does not match the configured bank account");

            verifyNoInteractions(bankTransactionInserter);
        }

        @Test
        @DisplayName("accountNumber lệch nhưng subAccount khớp → vẫn được chấp nhận")
        void acceptsPayload_whenSubAccountMatches() {
            // given
            SePayWebhookPayload payload = new SePayWebhookPayload(501L, "ACB", null,
                    "1111222333", ACCOUNT_NUMBER, null, "NAP TIEN " + DEPOSIT_CODE, "IN", null,
                    PAYLOAD_AMOUNT, null, "FT22110003");
            given(bankTransactionInserter.insertNew(any(), any(), any(), any())).willReturn(Optional.empty());

            // when
            sePayWebhookService.process(payload, "{}");

            // then
            verify(bankTransactionInserter).insertNew(any(), any(), any(), any());
        }

        @Test
        @DisplayName("tài khoản nhận chưa cấu hình trên server → 503 SERVICE_UNAVAILABLE")
        void rejectsPayload_whenReceivingAccountNotConfigured() {
            // given — service dựng tay với BankProperties tài khoản rỗng
            BankProperties blankProperties = new BankProperties();
            blankProperties.setAccountNumber(" ");
            SePayWebhookServiceImpl unconfiguredService = new SePayWebhookServiceImpl(
                    bankTransactionInserter, bankTransactionRepository, depositRequestRepository,
                    userAccountRepository, walletLedgerService, auditService, userNotificationService,
                    checkoutService, blankProperties, new DepositCodeExtractor(blankProperties),
                    discordBotService);
            SePayWebhookPayload payload = payload("NAP TIEN " + DEPOSIT_CODE, PAYLOAD_AMOUNT, "IN");

            // when/then
            assertThatThrownBy(() -> unconfiguredService.process(payload, "{}"))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE))
                    .hasMessageContaining("not configured");

            verifyNoInteractions(bankTransactionInserter);
        }
    }

    @Nested
    @DisplayName(" khi webhook trùng (idempotency) ")
    class Idempotency {

        @Test
        @DisplayName("webhook trùng (insert trượt unique constraint) → thoát im lặng, KHÔNG cộng tiền lần hai")
        void ignoresDuplicateWebhook_withoutCreditingAgain() {
            // given — insertNew trả về empty do conflict sepay_id/reference_code
            given(bankTransactionInserter.insertNew(any(), any(), any(), any())).willReturn(Optional.empty());
            SePayWebhookPayload payload = payload("NAP TIEN " + DEPOSIT_CODE, PAYLOAD_AMOUNT, "IN");

            // when
            sePayWebhookService.process(payload, "{}");

            // then — chỉ ghi 1 giao dịch ngân hàng, không chạm tới ví/deposit/checkout/audit
            verify(bankTransactionInserter).insertNew(any(), any(), any(), any());
            verifyNoInteractions(bankTransactionRepository, depositRequestRepository, userAccountRepository,
                    walletLedgerService, checkoutService, auditService, userNotificationService,
                    discordBotService);
        }
    }

    @Nested
    @DisplayName(" khi match deposit và cộng tiền ")
    class MatchAndCredit {

        @Test
        @DisplayName("match deposit PENDING + amount khớp → cộng ví đúng 1 lần, hoàn tất deposit, audit + notification")
        void creditsWallet_whenDepositMatches() {
            // given
            UserAccount user = owner();
            DepositRequest deposit = pendingDeposit(user);
            givenInsertCreatesTransaction();
            givenDepositCodeMatched(deposit);
            givenWalletCreditAvailable(user);
            given(bankTransaction.getId()).willReturn(BANK_TX_ID);
            given(walletTransaction.getId()).willReturn(WALLET_TX_ID);

            // when
            sePayWebhookService.process(payload("NAP TIEN " + DEPOSIT_CODE, PAYLOAD_AMOUNT, "IN"), "{}");

            // then — cộng tiền với đúng đối số
            verify(walletLedgerService).credit(eq(USER_ID), eq(new BigDecimal("100000.00")),
                    eq(WalletTransactionType.DEPOSIT), eq("DEPOSIT_REQUEST"), eq(DEPOSIT_ID),
                    eq("SePay deposit " + DEPOSIT_CODE), isNull());

            // then — deposit hoàn tất và bank transaction ghi CREDITED
            assertThat(deposit.getStatus()).isEqualTo(DepositStatus.COMPLETED);
            assertThat(deposit.getCompletedAt()).isNotNull();
            verify(bankTransaction).credit(deposit, walletTransaction);

            // then — side-effect nghiệp vụ
            verify(checkoutService).completePaidDeposit(DEPOSIT_ID);
            verify(auditService).recordSystem(eq("SEPAY_DEPOSIT_CREDITED"), eq("DEPOSIT_REQUEST"),
                    eq(DEPOSIT_ID), contains("bankTransactionId=" + BANK_TX_ID + ",walletTransactionId=" + WALLET_TX_ID));
            verify(userNotificationService).create(eq(USER_ID), eq("Deposit completed"),
                    contains(DEPOSIT_CODE), eq("DEPOSIT"), eq("/deposits/" + DEPOSIT_CODE));
            verify(discordBotService).sendDepositAlert(eq(DEPOSIT_CODE), eq(new BigDecimal("100000.00")),
                    eq("Nguyen Van A"), eq(ACCOUNT_NUMBER), startsWith("FT"));
        }

        @Test
        @DisplayName("transferType OUT (tiền ra) → đánh dấu IGNORED, không xử lý mã deposit")
        void ignoresOutgoingTransfer() {
            // given
            givenInsertCreatesTransaction();

            // when
            sePayWebhookService.process(payload("NAP TIEN " + DEPOSIT_CODE, PAYLOAD_AMOUNT, "OUT"), "{}");

            // then
            verify(bankTransaction).ignore("Only incoming transfer is eligible for wallet credit");
            verifyNoInteractions(depositRequestRepository, walletLedgerService, checkoutService, auditService);
        }

        @Test
        @DisplayName("transferType 'in' viết thường → vẫn được coi là tiền vào (case-insensitive)")
        void treatsLowercaseTransferType_asIncoming() {
            // given
            UserAccount user = owner();
            DepositRequest deposit = pendingDeposit(user);
            givenInsertCreatesTransaction();
            givenDepositCodeMatched(deposit);
            givenWalletCreditAvailable(user);

            // when
            sePayWebhookService.process(payload("NAP TIEN " + DEPOSIT_CODE, PAYLOAD_AMOUNT, "in"), "{}");

            // then
            verify(walletLedgerService).credit(any(), any(), any(), any(), any(), any(), any());
            assertThat(deposit.getStatus()).isEqualTo(DepositStatus.COMPLETED);
        }

        @Test
        @DisplayName("nội dung có nhiễu, candidate đầu không tồn tại → nhảy sang code PENDING phía sau")
        void picksFirstPendingDeposit_whenEarlierCandidatesUnknown() {
            // given
            UserAccount user = owner();
            DepositRequest deposit = pendingDeposit(user);
            givenInsertCreatesTransaction();
            given(depositRequestRepository.findByDepositCode("KDZZZZZZZ99")).willReturn(Optional.empty());
            given(depositRequestRepository.findByDepositCode(DEPOSIT_CODE)).willReturn(Optional.of(deposit));
            given(depositRequestRepository.findByDepositCodeForUpdate(DEPOSIT_CODE)).willReturn(Optional.of(deposit));
            givenWalletCreditAvailable(user);

            // when — content chứa 2 code: cái đầu không tồn tại, cái sau PENDING
            sePayWebhookService.process(
                    payload("CK 970422 KDZZZZZZZ99 nap tien " + DEPOSIT_CODE, PAYLOAD_AMOUNT, "IN"), "{}");

            // then
            verify(depositRequestRepository).findByDepositCodeForUpdate(DEPOSIT_CODE);
            verify(walletLedgerService).credit(any(), any(), any(), any(), any(), any(), any());
            assertThat(deposit.getStatus()).isEqualTo(DepositStatus.COMPLETED);
        }

        @Test
        @DisplayName("nội dung viết thường → DepositCodeExtractor vẫn nhận diện được mã (case-insensitive)")
        void findsDepositCode_inLowercaseContent() {
            // given
            UserAccount user = owner();
            DepositRequest deposit = pendingDeposit(user);
            givenInsertCreatesTransaction();
            givenDepositCodeMatched(deposit);
            givenWalletCreditAvailable(user);

            // when
            sePayWebhookService.process(payload("nap tien kdab12345678", PAYLOAD_AMOUNT, "IN"), "{}");

            // then
            verify(walletLedgerService).credit(any(), any(), any(), any(), any(), any(), any());
            assertThat(deposit.getStatus()).isEqualTo(DepositStatus.COMPLETED);
        }

        @Test
        @DisplayName("content không chứa mã nhưng payload.code có → parse qua DepositCodeExtractor từ payload.code")
        void findsDepositCode_fromPayloadCodeField() {
            // given
            UserAccount user = owner();
            DepositRequest deposit = pendingDeposit(user);
            givenInsertCreatesTransaction();
            givenDepositCodeMatched(deposit);
            givenWalletCreditAvailable(user);

            // when — content chỉ có nhiễu, mã nằm ở trường code (viết thường)
            SePayWebhookPayload payload = new SePayWebhookPayload(501L, "ACB", null,
                    ACCOUNT_NUMBER, ACCOUNT_NUMBER, DEPOSIT_CODE.toLowerCase(), "chuyen khoan tien", "IN", null,
                    PAYLOAD_AMOUNT, null, "FT22110004");
            sePayWebhookService.process(payload, "{}");

            // then
            verify(depositRequestRepository).findByDepositCodeForUpdate(DEPOSIT_CODE);
            verify(walletLedgerService).credit(any(), any(), any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("nội dung không có mã deposit nào → manual review, không cộng tiền")
        void marksManualReview_whenContentHasNoDepositCode() {
            // given
            givenInsertCreatesTransaction();

            // when
            sePayWebhookService.process(payload("chuyen khoan tien dien nuoc", PAYLOAD_AMOUNT, "IN"), "{}");

            // then
            verify(bankTransaction).manualReview("Deposit code not found in transfer content", null);
            verifyNoInteractions(depositRequestRepository, walletLedgerService, checkoutService, auditService);
        }

        @Test
        @DisplayName("mã tìm thấy nhưng không có deposit tương ứng → pre-filter loại → manual review 'Deposit code not found', không khoá FOR UPDATE")
        void marksManualReview_whenDepositNotFound() {
            // given
            givenInsertCreatesTransaction();
            given(depositRequestRepository.findByDepositCode(DEPOSIT_CODE)).willReturn(Optional.empty());

            // when
            sePayWebhookService.process(payload("NAP TIEN " + DEPOSIT_CODE, PAYLOAD_AMOUNT, "IN"), "{}");

            // then — tầng pre-filter (findByDepositCode) chỉ nhận deposit PENDING:
            // code lạ bị loại TRƯỚC khi chạm khoá FOR UPDATE (hành vi thật của extractDepositCode)
            verify(bankTransaction).manualReview("Deposit code not found in transfer content", null);
            verify(depositRequestRepository, never()).findByDepositCodeForUpdate(any());
            verifyNoInteractions(walletLedgerService, checkoutService, auditService, userNotificationService);
        }

        @Test
        @DisplayName("candidate tồn tại nhưng không PENDING → bị loại ở tầng pre-filter → manual review, không khoá deposit")
        void marksManualReview_whenNoCandidateIsPending() {
            // given — deposit đã COMPLETED từ trước
            UserAccount user = owner();
            DepositRequest completed = DepositRequestBuilder.aDeposit(user)
                    .withCode(DEPOSIT_CODE)
                    .withStatus(DepositStatus.COMPLETED)
                    .build();
            givenInsertCreatesTransaction();
            given(depositRequestRepository.findByDepositCode(DEPOSIT_CODE)).willReturn(Optional.of(completed));

            // when
            sePayWebhookService.process(payload("NAP TIEN " + DEPOSIT_CODE, PAYLOAD_AMOUNT, "IN"), "{}");

            // then — pre-filter chỉ nhận PENDING → COMPLETED bị loại TRƯỚC khi khoá FOR UPDATE
            verify(bankTransaction).manualReview("Deposit code not found in transfer content", null);
            verify(depositRequestRepository).findByDepositCode(DEPOSIT_CODE);
            verify(depositRequestRepository, never()).findByDepositCodeForUpdate(any());
            verifyNoInteractions(walletLedgerService, checkoutService, auditService, userNotificationService);
        }
    }

    @Nested
    @DisplayName(" khi deposit ở trạng thái không hợp lệ ")
    class GuardState {

        @Test
        @DisplayName("deposit đã CANCELLED → pre-filter loại (không PENDING) → manual review, KHÔNG cộng tiền, giữ nguyên trạng thái")
        void doesNotCredit_cancelledDeposit() {
            // given
            UserAccount user = owner();
            DepositRequest deposit = DepositRequestBuilder.aDeposit(user)
                    .withCode(DEPOSIT_CODE)
                    .withAmount(DEPOSIT_AMOUNT)
                    .withStatus(DepositStatus.CANCELLED)
                    .build();
            givenInsertCreatesTransaction();
            given(depositRequestRepository.findByDepositCode(DEPOSIT_CODE)).willReturn(Optional.of(deposit));

            // when
            sePayWebhookService.process(payload("NAP TIEN " + DEPOSIT_CODE, PAYLOAD_AMOUNT, "IN"), "{}");

            // then — pre-filter chỉ nhận PENDING → CANCELLED bị loại TRƯỚC khi khoá FOR UPDATE,
            // trạng thái deposit giữ nguyên (không markManualReview)
            verify(bankTransaction).manualReview("Deposit code not found in transfer content", null);
            assertThat(deposit.getStatus()).isEqualTo(DepositStatus.CANCELLED);
            verify(depositRequestRepository, never()).findByDepositCodeForUpdate(any());
            verifyNoInteractions(userAccountRepository, walletLedgerService, checkoutService,
                    auditService, userNotificationService);
        }

        @Test
        @DisplayName("deposit PENDING nhưng đã hết hạn → chuyển deposit sang MANUAL_REVIEW, không cộng tiền")
        void marksDepositManualReview_whenDepositExpired() {
            // given
            UserAccount user = owner();
            DepositRequest deposit = DepositRequestBuilder.aDeposit(user)
                    .withCode(DEPOSIT_CODE)
                    .withAmount(DEPOSIT_AMOUNT)
                    .withId(DEPOSIT_ID)
                    .expired()
                    .build();
            givenInsertCreatesTransaction();
            givenDepositCodeMatched(deposit);

            // when
            sePayWebhookService.process(payload("NAP TIEN " + DEPOSIT_CODE, PAYLOAD_AMOUNT, "IN"), "{}");

            // then
            verify(bankTransaction).manualReview("Deposit request expired", deposit);
            assertThat(deposit.getStatus()).isEqualTo(DepositStatus.MANUAL_REVIEW);
            verifyNoInteractions(userAccountRepository, walletLedgerService, checkoutService,
                    auditService, userNotificationService);
        }

        @Test
        @DisplayName("amount chuyển khoản lệch với deposit → deposit MANUAL_REVIEW, không cộng tiền")
        void marksDepositManualReview_whenAmountMismatch() {
            // given — deposit 100.000đ nhưng chuyển 50.000đ
            UserAccount user = owner();
            DepositRequest deposit = pendingDeposit(user);
            givenInsertCreatesTransaction();
            givenDepositCodeMatched(deposit);

            // when
            sePayWebhookService.process(payload("NAP TIEN " + DEPOSIT_CODE, new BigDecimal("50000"), "IN"), "{}");

            // then
            verify(bankTransaction).manualReview("Transfer amount does not match deposit request", deposit);
            assertThat(deposit.getStatus()).isEqualTo(DepositStatus.MANUAL_REVIEW);
            verifyNoInteractions(userAccountRepository, walletLedgerService, checkoutService,
                    auditService, userNotificationService);
        }

        @Test
        @DisplayName("transferAmount có quá 2 số thập phân → 400, không cộng tiền, deposit giữ PENDING")
        void rejectsTransferAmount_withMoreThanTwoDecimalPlaces() {
            // given
            UserAccount user = owner();
            DepositRequest deposit = pendingDeposit(user);
            givenInsertCreatesTransaction();
            givenDepositCodeMatched(deposit);

            // when/then
            assertThatThrownBy(() -> sePayWebhookService.process(
                    payload("NAP TIEN " + DEPOSIT_CODE, new BigDecimal("100000.999"), "IN"), "{}"))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST))
                    .hasMessageContaining("two decimal places");

            assertThat(deposit.getStatus()).isEqualTo(DepositStatus.PENDING);
            verifyNoInteractions(userAccountRepository, walletLedgerService, checkoutService, auditService);
        }
    }
}
