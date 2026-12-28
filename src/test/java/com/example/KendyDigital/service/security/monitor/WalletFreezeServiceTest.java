package com.example.KendyDigital.service.security.monitor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.example.KendyDigital.model.user.UserAccount;
import com.example.KendyDigital.repository.UserAccountRepository;
import com.example.KendyDigital.service.audit.AuditService;
import com.example.KendyDigital.service.notification.UserNotificationService;
import com.example.KendyDigital.testsupport.builder.UserAccountBuilder;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * Unit test đóng băng/mở đóng băng ví trong quy trình ứng phó chiếm đoạt tài khoản.
 * <p>Ví bị đóng băng sẽ chặn debit từ phía user (kiểm chứng trạng thái trên
 * {@link UserAccount#freezeWallet(String, Long)}) nhưng vẫn cho nạp/hoàn tiền.</p>
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("WalletFreezeService — đóng băng ví khi có rủi ro")
class WalletFreezeServiceTest {

    private static final Long USER_ID = 42L;
    private static final Long ADMIN_ID = 99L;

    @Mock
    private UserAccountRepository userAccountRepository;
    @Mock
    private AuditService auditService;
    @Mock
    private UserNotificationService userNotificationService;

    @InjectMocks
    private WalletFreezeService walletFreezeService;

    @Nested
    @DisplayName(" khi đóng băng ví (freeze) ")
    class Freeze {

        @Test
        @DisplayName("freeze đặt cờ walletFrozen qua UserAccount.freezeWallet và lưu lại")
        void freezeMarksWalletFrozen_andSavesUser() {
            // given
            UserAccount user = UserAccountBuilder.aUser().withId(USER_ID).build();
            given(userAccountRepository.findByIdForUpdate(USER_ID)).willReturn(Optional.of(user));

            // when
            walletFreezeService.freeze(USER_ID, "suspicious activity", ADMIN_ID);

            // then — trạng thái entity bị đóng băng (debit phía sau sẽ bị chặn)
            assertThat(user.isWalletFrozen()).isTrue();
            assertThat(user.getWalletFrozenReason()).isEqualTo("suspicious activity");
            assertThat(user.getWalletFrozenBy()).isEqualTo(ADMIN_ID);
            assertThat(user.getWalletFrozenAt()).isNotNull();
            verify(userAccountRepository).save(user);
            verify(userAccountRepository).findByIdForUpdate(USER_ID);
        }

        @Test
        @DisplayName("actor là admin → audit ghi SECURITY_WALLET_FROZEN + notification cho user")
        void freezesWithAdminAudit_andNotifiesUser() {
            // given
            UserAccount user = UserAccountBuilder.aUser().withId(USER_ID).build();
            given(userAccountRepository.findByIdForUpdate(USER_ID)).willReturn(Optional.of(user));

            // when
            walletFreezeService.freeze(USER_ID, "suspicious activity", ADMIN_ID);

            // then
            verify(auditService).recordAdmin(ADMIN_ID, "SECURITY_WALLET_FROZEN", "USER", USER_ID,
                    "reason=suspicious activity");
            verify(userNotificationService).create(eq(USER_ID), eq("Wallet temporarily frozen"),
                    anyString(), eq("SECURITY"), eq("/account/security"));
        }

        @ParameterizedTest(name = "[{index}] actorUserId = {0} → ghi audit bằng hệ thống/admin tương ứng")
        @NullSource
        @ValueSource(longs = 99L)
        @DisplayName("audit chọn recordSystem (actor null) hoặc recordAdmin (actor admin)")
        void writesSystemOrAdminAudit_dependingOnActor(Long actorUserId) {
            // given
            UserAccount user = UserAccountBuilder.aUser().withId(USER_ID).build();
            given(userAccountRepository.findByIdForUpdate(USER_ID)).willReturn(Optional.of(user));

            // when
            walletFreezeService.freeze(USER_ID, "suspicious", actorUserId);

            // then
            if (actorUserId == null) {
                verify(auditService).recordSystem("SECURITY_WALLET_FROZEN", "USER", USER_ID, "reason=suspicious");
                verify(auditService, never()).recordAdmin(any(), anyString(), anyString(), any(), anyString());
            } else {
                verify(auditService).recordAdmin(actorUserId, "SECURITY_WALLET_FROZEN", "USER", USER_ID,
                        "reason=suspicious");
                verify(auditService, never()).recordSystem(anyString(), anyString(), any(), anyString());
            }
        }

        @Test
        @DisplayName("ví đã frozen trước đó → bỏ qua, không lưu/audit/thông báo lần nữa")
        void skipsFreeze_whenAlreadyFrozen() {
            // given
            UserAccount user = UserAccountBuilder.aUser().withId(USER_ID).frozen("previous freeze").build();
            given(userAccountRepository.findByIdForUpdate(USER_ID)).willReturn(Optional.of(user));

            // when
            walletFreezeService.freeze(USER_ID, "new reason", ADMIN_ID);

            // then — idempotent, giữ nguyên lý do cũ
            assertThat(user.getWalletFrozenReason()).isEqualTo("previous freeze");
            verify(userAccountRepository, never()).save(any());
            verify(auditService, never()).recordAdmin(any(), anyString(), anyString(), any(), anyString());
            verify(auditService, never()).recordSystem(anyString(), anyString(), any(), anyString());
            verify(userNotificationService, never()).create(any(), anyString(), anyString(), anyString(), anyString());
        }

        @Test
        @DisplayName("user không tồn tại → 404, không lưu gì")
        void throws404_whenUserNotFound() {
            // given
            given(userAccountRepository.findByIdForUpdate(USER_ID)).willReturn(Optional.empty());

            // when/then
            assertThatThrownBy(() -> walletFreezeService.freeze(USER_ID, "suspicious", ADMIN_ID))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));

            verify(userAccountRepository, never()).save(any());
        }
    }

    @Nested
    @DisplayName(" khi mở đóng băng ví (unfreeze) ")
    class Unfreeze {

        @Test
        @DisplayName("unfreeze xóa sạch cờ/lý do/thời điểm và lưu lại")
        void unfreezeClearsFrozenState_andSavesUser() {
            // given
            UserAccount user = UserAccountBuilder.aUser().withId(USER_ID).frozen("suspicious activity").build();
            given(userAccountRepository.findByIdForUpdate(USER_ID)).willReturn(Optional.of(user));

            // when
            walletFreezeService.unfreeze(USER_ID, "cleared", ADMIN_ID);

            // then
            assertThat(user.isWalletFrozen()).isFalse();
            assertThat(user.getWalletFrozenReason()).isNull();
            assertThat(user.getWalletFrozenAt()).isNull();
            assertThat(user.getWalletFrozenBy()).isNull();
            verify(userAccountRepository).save(user);
        }

        @Test
        @DisplayName("unfreeze ghi audit SECURITY_WALLET_UNFROZEN + notification")
        void unfreezesWithAdminAudit_andNotifiesUser() {
            // given
            UserAccount user = UserAccountBuilder.aUser().withId(USER_ID).frozen("suspicious activity").build();
            given(userAccountRepository.findByIdForUpdate(USER_ID)).willReturn(Optional.of(user));

            // when
            walletFreezeService.unfreeze(USER_ID, "cleared", ADMIN_ID);

            // then
            verify(auditService).recordAdmin(ADMIN_ID, "SECURITY_WALLET_UNFROZEN", "USER", USER_ID, "reason=cleared");
            verify(userNotificationService).create(eq(USER_ID), eq("Wallet unfrozen"),
                    anyString(), eq("SECURITY"), eq("/account/security"));
        }

        @Test
        @DisplayName("ví không bị frozen → bỏ qua, không lưu/audit/thông báo")
        void skipsUnfreeze_whenNotFrozen() {
            // given
            UserAccount user = UserAccountBuilder.aUser().withId(USER_ID).build();
            given(userAccountRepository.findByIdForUpdate(USER_ID)).willReturn(Optional.of(user));

            // when
            walletFreezeService.unfreeze(USER_ID, "cleared", ADMIN_ID);

            // then
            verify(userAccountRepository, never()).save(any());
            verify(auditService, never()).recordAdmin(any(), anyString(), anyString(), any(), anyString());
            verify(userNotificationService, never()).create(any(), anyString(), anyString(), anyString(), anyString());
        }

        @Test
        @DisplayName("user không tồn tại → 404")
        void throws404_whenUserNotFound() {
            // given
            given(userAccountRepository.findByIdForUpdate(USER_ID)).willReturn(Optional.empty());

            // when/then
            assertThatThrownBy(() -> walletFreezeService.unfreeze(USER_ID, "cleared", ADMIN_ID))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        }
    }

    @Nested
    @DisplayName(" khi kiểm tra trạng thái (isFrozen) ")
    class IsFrozen {

        @Test
        @DisplayName("trả true khi ví frozen, false khi không frozen hoặc user không tồn tại")
        void reflectsFrozenState_ofUser() {
            // given
            UserAccount frozenUser = UserAccountBuilder.aUser().withId(1L).frozen("fraud").build();
            UserAccount normalUser = UserAccountBuilder.aUser().withId(2L).build();
            given(userAccountRepository.findById(1L)).willReturn(Optional.of(frozenUser));
            given(userAccountRepository.findById(2L)).willReturn(Optional.of(normalUser));
            given(userAccountRepository.findById(3L)).willReturn(Optional.empty());

            // when/then
            assertThat(walletFreezeService.isFrozen(1L)).isTrue();
            assertThat(walletFreezeService.isFrozen(2L)).isFalse();
            assertThat(walletFreezeService.isFrozen(3L)).isFalse();
        }
    }
}
