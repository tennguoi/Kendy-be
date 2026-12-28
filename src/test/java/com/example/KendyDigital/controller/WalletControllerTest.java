package com.example.KendyDigital.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;

import com.example.KendyDigital.common.ApiExceptionHandler;
import com.example.KendyDigital.common.AttackPatternFilter;
import com.example.KendyDigital.common.IpBanFilter;
import com.example.KendyDigital.common.MaintenanceModeFilter;
import com.example.KendyDigital.common.RateLimitFilter;
import com.example.KendyDigital.common.RequestIdFilter;
import com.example.KendyDigital.common.SecurityHeadersFilter;
import com.example.KendyDigital.common.SecurityResponseSignalFilter;
import com.example.KendyDigital.common.ServerTimeFilter;
import com.example.KendyDigital.config.AppSecurityProperties;
import com.example.KendyDigital.config.SecurityConfig;
import com.example.KendyDigital.dto.wallet.response.WalletSummaryResponse;
import com.example.KendyDigital.dto.wallet.response.WalletTransactionResponse;
import com.example.KendyDigital.model.user.UserRole;
import com.example.KendyDigital.model.wallet.WalletTransactionDirection;
import com.example.KendyDigital.model.wallet.WalletTransactionType;
import com.example.KendyDigital.security.ApiKeyAuthenticationFilter;
import com.example.KendyDigital.security.BearerTokenAuthenticationFilter;
import com.example.KendyDigital.security.OAuth2AuthenticationFailureHandler;
import com.example.KendyDigital.security.OAuth2AuthenticationSuccessHandler;
import com.example.KendyDigital.service.wallet.WalletService;
import com.example.KendyDigital.testsupport.web.WebMvcSliceSupport;

/**
 * Slice test WalletController — đọc số dư & lịch sử giao dịch (4 endpoint thật):
 * GET /api/wallet, GET /transactions (filter type/direction), GET /transactions/search,
 * GET /transactions/{id} (chống IDOR).
 */
@WebMvcTest(WalletController.class)
@Import({ApiExceptionHandler.class, SecurityConfig.class, WebMvcSliceSupport.OAuth2ClientTestConfig.class})
@EnableConfigurationProperties(AppSecurityProperties.class)
@DisplayName("WalletController — /api/wallet")
class WalletControllerTest {

    private static final Long USER_ID = 4230L;
    private static final String USER_EMAIL = "wallet-user-4230@example.com";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private WalletService walletService;

    // Mock TẤT CẢ bean mà SecurityConfig cần (filter mock → pass-through, không chạy logic thật)
    @MockitoBean
    private BearerTokenAuthenticationFilter bearerTokenAuthenticationFilter;
    @MockitoBean
    private ApiKeyAuthenticationFilter apiKeyAuthenticationFilter;
    @MockitoBean
    private RequestIdFilter requestIdFilter;
    @MockitoBean
    private RateLimitFilter rateLimitFilter;
    @MockitoBean
    private MaintenanceModeFilter maintenanceModeFilter;
    @MockitoBean
    private ServerTimeFilter serverTimeFilter;
    @MockitoBean
    private SecurityHeadersFilter securityHeadersFilter;
    @MockitoBean
    private IpBanFilter ipBanFilter;
    @MockitoBean
    private AttackPatternFilter attackPatternFilter;
    @MockitoBean
    private SecurityResponseSignalFilter securityResponseSignalFilter;
    @MockitoBean
    private OAuth2AuthenticationSuccessHandler oAuth2AuthenticationSuccessHandler;
    @MockitoBean
    private OAuth2AuthenticationFailureHandler oAuth2AuthenticationFailureHandler;

    /**
     * Filter bị mock nên không chạy logic thật; nhưng doFilter của OncePerRequestFilter KHÔNG final —
     * để mock mặc định (no-op) thì filter chain đứt, request không bao giờ tới controller.
     */
    @BeforeEach
    void letMockedFiltersPassThrough() throws Exception {
        WebMvcSliceSupport.passThroughFilters(bearerTokenAuthenticationFilter, apiKeyAuthenticationFilter,
                requestIdFilter, rateLimitFilter, maintenanceModeFilter, serverTimeFilter,
                securityHeadersFilter, ipBanFilter, attackPatternFilter, securityResponseSignalFilter);
    }

    // ---------- helper ----------

    /** Principal mô phỏng đúng thứ BearerTokenAuthenticationFilter tạo: AuthenticatedUser + ROLE_<role>. */
    private static RequestPostProcessor asUser() {
        return WebMvcSliceSupport.authenticatedUser(USER_ID, USER_EMAIL, UserRole.USER);
    }

    private static WalletTransactionResponse transactionResponse(WalletTransactionType type,
            WalletTransactionDirection direction, String code) {
        return transactionResponse(UUID.randomUUID(), type, direction, code);
    }

    private static WalletTransactionResponse transactionResponse(UUID transactionId,
            WalletTransactionType type, WalletTransactionDirection direction, String code) {
        return new WalletTransactionResponse(
                transactionId,
                code,
                type,
                direction,
                new BigDecimal("150000.00"),
                new BigDecimal("850000.00"),
                new BigDecimal("1000000.00"),
                "DEPOSIT",
                99L,
                "Nap tien qua SePay",
                Instant.now());
    }

    @Nested
    @DisplayName(" khi XEM SỐ DƯ (GET /api/wallet) ")
    class GetWalletSummary {

        @Test
        @DisplayName("JWT user thường → 200 + shape JSON: userId, balance, recentTransactions")
        void returns200_withSummaryShape_forRegularUser() throws Exception {
            // given
            var transaction = transactionResponse(WalletTransactionType.DEPOSIT,
                    WalletTransactionDirection.CREDIT, "WT-" + UUID.randomUUID().toString().substring(0, 10));
            when(walletService.getWallet(USER_ID))
                    .thenReturn(new WalletSummaryResponse(UUID.randomUUID(),
                            new BigDecimal("1000000.50"), List.of(transaction)));

            // when
            mockMvc.perform(get("/api/wallet").with(asUser()))
                    // then
                    .andExpect(status().isOk())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                    .andExpect(jsonPath("$.userId").exists())
                    .andExpect(jsonPath("$.balance").value(1000000.5))
                    .andExpect(jsonPath("$.recentTransactions.length()").value(1))
                    .andExpect(jsonPath("$.recentTransactions[0].transactionCode").value(transaction.transactionCode()))
                    .andExpect(jsonPath("$.recentTransactions[0].type").value("DEPOSIT"))
                    .andExpect(jsonPath("$.recentTransactions[0].direction").value("CREDIT"));

            // then — service nhận đúng userId của principal
            verify(walletService).getWallet(USER_ID);
        }

        @Test
        @DisplayName("User chưa có ví (service ném NOT_FOUND 'User not found') → 404")
        void returns404_whenWalletNotFound() throws Exception {
            // given — nghiệp vụ thật của WalletServiceImpl
            when(walletService.getWallet(USER_ID))
                    .thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found"));

            // when
            mockMvc.perform(get("/api/wallet").with(asUser()))
                    // then
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        }

        @Test
        @DisplayName("Không có token → AuthorizationFilter chặn trước controller (entry point mặc định → 403)")
        void rejectsUnauthenticatedRequest_whenNoToken() throws Exception {
            // when — không .with(...)
            mockMvc.perform(get("/api/wallet"))
                    // then — chuỗi API không bật httpBasic/formLogin → Http403ForbiddenEntryPoint → 403
                    .andExpect(status().isForbidden());

            verify(walletService, times(0)).getWallet(any());
        }
    }

    @Nested
    @DisplayName(" khi LỌC lịch sử giao dịch (GET /api/wallet/transactions) ")
    class ListTransactions {

        @Test
        @DisplayName("Filter type=DEPOSIT&direction=CREDIT&page=1&size=50 → service nhận đúng bộ lọc, shape ledger đầy đủ")
        void passesTypeAndDirectionFiltersToService() throws Exception {
            // given
            var credit = transactionResponse(WalletTransactionType.DEPOSIT,
                    WalletTransactionDirection.CREDIT, "WT-" + UUID.randomUUID().toString().substring(0, 10));
            when(walletService.listTransactions(eq(USER_ID), eq(WalletTransactionType.DEPOSIT),
                    eq(WalletTransactionDirection.CREDIT), eq(1), eq(50)))
                    .thenReturn(List.of(credit));

            // when
            mockMvc.perform(get("/api/wallet/transactions")
                            .with(asUser())
                            .param("type", "DEPOSIT")
                            .param("direction", "CREDIT")
                            .param("page", "1")
                            .param("size", "50"))
                    // then — ledger ghi đủ balanceBefore/balanceAfter
                    .andExpect(status().isOk())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                    .andExpect(jsonPath("$.length()").value(1))
                    .andExpect(jsonPath("$[0].type").value("DEPOSIT"))
                    .andExpect(jsonPath("$[0].direction").value("CREDIT"))
                    .andExpect(jsonPath("$[0].amount").value(150000.0))
                    .andExpect(jsonPath("$[0].balanceBefore").value(850000.0))
                    .andExpect(jsonPath("$[0].balanceAfter").value(1000000.0))
                    .andExpect(jsonPath("$[0].transactionCode").exists())
                    .andExpect(jsonPath("$[0].createdAt").exists());

            verify(walletService).listTransactions(eq(USER_ID), eq(WalletTransactionType.DEPOSIT),
                    eq(WalletTransactionDirection.CREDIT), eq(1), eq(50));
        }

        @Test
        @DisplayName("Không truyền filter → type/direction null, page=0, size=20 (default)")
        void usesNullFiltersAndDefaultPaging_whenNoParams() throws Exception {
            // given
            when(walletService.listTransactions(eq(USER_ID), isNull(), isNull(), eq(0), eq(20)))
                    .thenReturn(List.of());

            // when
            mockMvc.perform(get("/api/wallet/transactions").with(asUser()))
                    // then
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(0));

            verify(walletService).listTransactions(eq(USER_ID), isNull(), isNull(), eq(0), eq(20));
        }

        @Test
        @DisplayName("type không nằm trong enum → 400 (không chạm service)")
        void returns400_whenTypeIsUnknownEnumValue() throws Exception {
            // when — ConversionFailed → MethodArgumentTypeMismatchException → DefaultHandlerExceptionResolver
            mockMvc.perform(get("/api/wallet/transactions")
                            .with(asUser())
                            .param("type", "KHONG_HOP_LE"))
                    // then
                    .andExpect(status().isBadRequest());

            verify(walletService, times(0)).listTransactions(any(), any(), any(), anyInt(), anyInt());
        }
    }

    @Nested
    @DisplayName(" khi TÌM KIẾM giao dịch (GET /api/wallet/transactions/search) ")
    class SearchTransactions {

        @Test
        @DisplayName("query + filter + phân trang → service nhận đủ tham số")
        void passesQueryAndFiltersToService() throws Exception {
            // given
            var refund = transactionResponse(WalletTransactionType.REFUND,
                    WalletTransactionDirection.CREDIT, "WT-" + UUID.randomUUID().toString().substring(0, 10));
            when(walletService.searchTransactions(eq(USER_ID), eq("WT0001"),
                    eq(WalletTransactionType.REFUND), eq(WalletTransactionDirection.CREDIT), eq(2), eq(10)))
                    .thenReturn(List.of(refund));

            // when
            mockMvc.perform(get("/api/wallet/transactions/search")
                            .with(asUser())
                            .param("query", "WT0001")
                            .param("type", "REFUND")
                            .param("direction", "CREDIT")
                            .param("page", "2")
                            .param("size", "10"))
                    // then
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(1))
                    .andExpect(jsonPath("$[0].type").value("REFUND"));

            verify(walletService).searchTransactions(eq(USER_ID), eq("WT0001"),
                    eq(WalletTransactionType.REFUND), eq(WalletTransactionDirection.CREDIT), eq(2), eq(10));
        }
    }

    @Nested
    @DisplayName(" khi XEM CHI TIẾT một giao dịch (GET /transactions/{id}) ")
    class GetTransactionDetail {

        @Test
        @DisplayName("Giao dịch của chính mình → 200 + shape đầy đủ")
        void returns200_whenTransactionBelongsToUser() throws Exception {
            // given
            UUID transactionId = UUID.randomUUID();
            when(walletService.getTransaction(eq(USER_ID), eq(transactionId)))
                    .thenReturn(transactionResponse(transactionId, WalletTransactionType.PURCHASE,
                            WalletTransactionDirection.DEBIT, "WT-" + UUID.randomUUID().toString().substring(0, 10)));

            // when
            mockMvc.perform(get("/api/wallet/transactions/{id}", transactionId).with(asUser()))
                    // then
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.id").value(transactionId.toString()))
                    .andExpect(jsonPath("$.type").value("PURCHASE"))
                    .andExpect(jsonPath("$.direction").value("DEBIT"))
                    .andExpect(jsonPath("$.referenceType").value("DEPOSIT"))
                    .andExpect(jsonPath("$.description").value("Nap tien qua SePay"));
        }

        @Test
        @DisplayName("Giao dịch của user khác (IDOR) → 404 + code NOT_FOUND")
        void returns404_whenTransactionBelongsToAnotherUser() throws Exception {
            // given — nghiệp vụ thật của WalletServiceImpl: tra theo (userId, publicId)
            UUID foreignTransactionId = UUID.randomUUID();
            when(walletService.getTransaction(eq(USER_ID), eq(foreignTransactionId)))
                    .thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "Wallet transaction not found"));

            // when
            mockMvc.perform(get("/api/wallet/transactions/{id}", foreignTransactionId).with(asUser()))
                    // then
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("NOT_FOUND"))
                    .andExpect(jsonPath("$.message").value("The requested resource was not found."));
        }
    }
}
