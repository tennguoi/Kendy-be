package com.example.KendyDigital.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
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
import com.example.KendyDigital.dto.deposit.response.DepositQrResponse;
import com.example.KendyDigital.dto.deposit.response.DepositResponse;
import com.example.KendyDigital.dto.deposit.response.DepositStatusResponse;
import com.example.KendyDigital.model.deposit.DepositStatus;
import com.example.KendyDigital.model.user.UserRole;
import com.example.KendyDigital.security.ApiKeyAuthenticationFilter;
import com.example.KendyDigital.security.BearerTokenAuthenticationFilter;
import com.example.KendyDigital.security.OAuth2AuthenticationFailureHandler;
import com.example.KendyDigital.security.OAuth2AuthenticationSuccessHandler;
import com.example.KendyDigital.service.deposit.DepositService;
import com.example.KendyDigital.testsupport.web.WebMvcSliceSupport;

/**
 * Slice test DepositController — vòng đời nạp tiền (6 endpoint thật):
 * POST /api/deposits, GET /api/deposits, GET /{code}, GET /{code}/status,
 * GET /{code}/qr, POST /{code}/cancel.
 */
@WebMvcTest(DepositController.class)
@Import({ApiExceptionHandler.class, SecurityConfig.class, WebMvcSliceSupport.OAuth2ClientTestConfig.class})
@EnableConfigurationProperties(AppSecurityProperties.class)
@DisplayName("DepositController — /api/deposits")
class DepositControllerTest {

    private static final Long USER_ID = 4220L;
    private static final String USER_EMAIL = "deposit-user-4220@example.com";
    private static final UUID USER_PUBLIC_ID = UUID.randomUUID();

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private DepositService depositService;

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

    private static String uniqueDepositCode() {
        return "DEP-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    private static DepositResponse depositResponse(String depositCode, DepositStatus status, BigDecimal amount) {
        return new DepositResponse(
                UUID.randomUUID(),
                depositCode,
                USER_PUBLIC_ID,
                amount,
                "TestBank",
                "0123456789",
                "TEST OWNER",
                "KD998877 " + depositCode,
                "bank=TestBank;account=0123456789;amount=" + amount.toPlainString(),
                "https://img.vietqr.io/image/TestBank-0123456789-compact2.png",
                status,
                Instant.now().plus(30, ChronoUnit.MINUTES),
                status == DepositStatus.COMPLETED ? Instant.now() : null);
    }

    private ResultActions createDeposit(String body) throws Exception {
        return mockMvc.perform(post("/api/deposits")
                .with(asUser())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    @Nested
    @DisplayName(" khi TẠO yêu cầu nạp tiền (POST /api/deposits) ")
    class CreateDeposit {

        @Test
        @DisplayName("amount hợp lệ (>= 1.000đ) → 200 + shape JSON đầy đủ của DepositResponse")
        void returns200_withJsonShape_whenAmountIsValid() throws Exception {
            // given
            String depositCode = uniqueDepositCode();
            when(depositService.createDeposit(eq(USER_ID), any()))
                    .thenReturn(depositResponse(depositCode, DepositStatus.PENDING, new BigDecimal("500000.00")));

            // when
            createDeposit("{\"amount\": 500000.00}")
                    // then — controller trả DTO trực tiếp → 200
                    .andExpect(status().isOk())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                    .andExpect(jsonPath("$.depositCode").value(depositCode))
                    .andExpect(jsonPath("$.amount").value(500000.0))
                    .andExpect(jsonPath("$.status").value("PENDING"))
                    .andExpect(jsonPath("$.bankName").value("TestBank"))
                    .andExpect(jsonPath("$.bankAccount").value("0123456789"))
                    .andExpect(jsonPath("$.transferContent").value("KD998877 " + depositCode))
                    .andExpect(jsonPath("$.qrPayload").exists())
                    .andExpect(jsonPath("$.qrImageUrl").exists())
                    .andExpect(jsonPath("$.expiredAt").exists())
                    .andExpect(jsonPath("$.completedAt").doesNotExist());

            // then — service nhận đúng amount đã binding
            verify(depositService).createDeposit(eq(USER_ID), argThat(
                    request -> new BigDecimal("500000.00").compareTo(request.amount()) == 0));
        }

        @ParameterizedTest(name = "[{index}] amount = {0} → 400")
        @ValueSource(strings = {"999.99", "0", "-50000"})
        @DisplayName("amount < 1.000đ (@DecimalMin exclusive) → 400 + details trỏ field amount")
        void returns400_whenAmountBelowMinimum(String amount) throws Exception {
            // when
            createDeposit("{\"amount\": %s}".formatted(amount))
                    // then
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.status").value(400))
                    .andExpect(jsonPath("$.code").value("VALIDATION"))
                    .andExpect(jsonPath("$.details[0].field").value("amount"));

            // then — không chạm service
            verify(depositService, times(0)).createDeposit(any(), any());
        }

        @Test
        @DisplayName("Thiếu amount (@NotNull) → 400 + details trỏ field amount")
        void returns400_whenAmountMissing() throws Exception {
            // when
            createDeposit("{}")
                    // then
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION"))
                    .andExpect(jsonPath("$.details[0].field").value("amount"));

            verify(depositService, times(0)).createDeposit(any(), any());
        }

        @Test
        @DisplayName("User INACTIVE (service ném FORBIDDEN 'User is not active') → 403 + code FORBIDDEN")
        void returns403_whenUserIsInactive() throws Exception {
            // given — nghiệp vụ thật của DepositServiceImpl
            when(depositService.createDeposit(eq(USER_ID), any()))
                    .thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "User is not active"));

            // when
            createDeposit("{\"amount\": 100000.00}")
                    // then
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("FORBIDDEN"))
                    .andExpect(jsonPath("$.message").value("User is not active"));
        }

        @Test
        @DisplayName("Không có token → AuthorizationFilter chặn trước controller (entry point mặc định → 403)")
        void rejectsUnauthenticatedRequest_whenNoToken() throws Exception {
            // when — không .with(...)
            mockMvc.perform(post("/api/deposits")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"amount\": 100000.00}"))
                    // then
                    .andExpect(status().isForbidden());

            verify(depositService, times(0)).createDeposit(any(), any());
        }
    }

    @Nested
    @DisplayName(" khi TRA CỨU danh sách & chi tiết ")
    class QueryDeposits {

        @Test
        @DisplayName("GET /api/deposits → 200 + mảng deposit, mặc định page=0 size=20, status=null")
        void returns200_withDepositList_usingDefaultPaging() throws Exception {
            // given
            String firstCode = uniqueDepositCode();
            String secondCode = uniqueDepositCode();
            when(depositService.listByUser(eq(USER_ID), isNull(), eq(0), eq(20)))
                    .thenReturn(List.of(
                            depositResponse(firstCode, DepositStatus.PENDING, new BigDecimal("100000.00")),
                            depositResponse(secondCode, DepositStatus.COMPLETED, new BigDecimal("250000.00"))));

            // when — không truyền tham số
            mockMvc.perform(get("/api/deposits").with(asUser()))
                    // then
                    .andExpect(status().isOk())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                    .andExpect(jsonPath("$.length()").value(2))
                    .andExpect(jsonPath("$[0].depositCode").value(firstCode))
                    .andExpect(jsonPath("$[0].status").value("PENDING"))
                    .andExpect(jsonPath("$[1].depositCode").value(secondCode))
                    .andExpect(jsonPath("$[1].status").value("COMPLETED"));

            // then — tham số mặc định đi vào service nguyên giá trị
            verify(depositService).listByUser(eq(USER_ID), isNull(), eq(0), eq(20));
        }

        @Test
        @DisplayName("GET /api/deposits?status=PENDING&page=1&size=5 → service nhận đúng bộ lọc")
        void passesFilterAndPagingToService() throws Exception {
            // given
            when(depositService.listByUser(eq(USER_ID), eq(DepositStatus.PENDING), eq(1), eq(5)))
                    .thenReturn(List.of());

            // when
            mockMvc.perform(get("/api/deposits")
                            .with(asUser())
                            .param("status", "PENDING")
                            .param("page", "1")
                            .param("size", "5"))
                    // then
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(0));

            verify(depositService).listByUser(eq(USER_ID), eq(DepositStatus.PENDING), eq(1), eq(5));
        }

        @Test
        @DisplayName("GET /{code} của user khác (IDOR) → 404 + code NOT_FOUND")
        void returns404_whenDepositBelongsToAnotherUser() throws Exception {
            // given — nghiệp vụ thật: DepositServiceImpl tra theo (userId, depositCode)
            String foreignCode = uniqueDepositCode();
            when(depositService.getDepositForUser(eq(USER_ID), eq(foreignCode)))
                    .thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "Deposit not found"));

            // when
            mockMvc.perform(get("/api/deposits/{depositCode}", foreignCode).with(asUser()))
                    // then
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("NOT_FOUND"))
                    .andExpect(jsonPath("$.message").value("The requested resource was not found."));
        }

        @Test
        @DisplayName("GET /{code}/status → 200 + shape DepositStatusResponse")
        void returns200_withStatusShape() throws Exception {
            // given
            String depositCode = uniqueDepositCode();
            when(depositService.statusForUser(eq(USER_ID), eq(depositCode)))
                    .thenReturn(new DepositStatusResponse(depositCode, DepositStatus.PENDING,
                            Instant.now().plus(30, ChronoUnit.MINUTES), null, Instant.now()));

            // when
            mockMvc.perform(get("/api/deposits/{depositCode}/status", depositCode).with(asUser()))
                    // then
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.depositCode").value(depositCode))
                    .andExpect(jsonPath("$.status").value("PENDING"))
                    .andExpect(jsonPath("$.expiredAt").exists())
                    .andExpect(jsonPath("$.completedAt").doesNotExist())
                    .andExpect(jsonPath("$.serverTime").exists());
        }

        @Test
        @DisplayName("GET /{code}/qr → 200 + shape DepositQrResponse")
        void returns200_withQrShape() throws Exception {
            // given
            String depositCode = uniqueDepositCode();
            when(depositService.qrForUser(eq(USER_ID), eq(depositCode)))
                    .thenReturn(new DepositQrResponse(depositCode, "KD998877 " + depositCode,
                            "bank=TestBank;account=0123456789;amount=100000.00",
                            "https://img.vietqr.io/image/TestBank-0123456789-compact2.png"));

            // when
            mockMvc.perform(get("/api/deposits/{depositCode}/qr", depositCode).with(asUser()))
                    // then
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.depositCode").value(depositCode))
                    .andExpect(jsonPath("$.transferContent").value("KD998877 " + depositCode))
                    .andExpect(jsonPath("$.qrPayload").exists())
                    .andExpect(jsonPath("$.qrImageUrl").exists());
        }

        @Test
        @DisplayName("Không có token → 403")
        void rejectsUnauthenticatedListRequest_whenNoToken() throws Exception {
            // when
            mockMvc.perform(get("/api/deposits"))
                    // then
                    .andExpect(status().isForbidden());
        }
    }

    @Nested
    @DisplayName(" khi HỦY yêu cầu nạp tiền (POST /{code}/cancel) ")
    class CancelDeposit {

        @Test
        @DisplayName("User chủ deposit + deposit còn chờ → 200 + status CANCELLED")
        void returns200_whenOwnerCancelsPendingDeposit() throws Exception {
            // given
            String depositCode = uniqueDepositCode();
            when(depositService.cancelForUser(eq(USER_ID), eq(depositCode), any()))
                    .thenReturn(depositResponse(depositCode, DepositStatus.CANCELLED, new BigDecimal("300000.00")));

            // when
            mockMvc.perform(post("/api/deposits/{depositCode}/cancel", depositCode)
                            .with(asUser())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"reason\": \"Doi ngan hang khac\"}"))
                    // then
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.depositCode").value(depositCode))
                    .andExpect(jsonPath("$.status").value("CANCELLED"));

            // then — reason đi vào service nguyên vẹn
            verify(depositService).cancelForUser(eq(USER_ID), eq(depositCode), argThat(
                    request -> "Doi ngan hang khac".equals(request.reason())));
        }

        @Test
        @DisplayName("reason để trống (@NotBlank) → 400 + details trỏ field reason")
        void returns400_whenReasonIsBlank() throws Exception {
            // given
            String depositCode = uniqueDepositCode();

            // when
            mockMvc.perform(post("/api/deposits/{depositCode}/cancel", depositCode)
                            .with(asUser())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"reason\": \"   \"}"))
                    // then
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION"))
                    .andExpect(jsonPath("$.details[0].field").value("reason"));

            verify(depositService, times(0)).cancelForUser(any(), any(), any());
        }

        @Test
        @DisplayName("Deposit không còn chờ (guard status) → 409 + code CONFLICT")
        void returns409_whenDepositIsNotPending() throws Exception {
            // given — nghiệp vụ thật: cancel deposit đã COMPLETED → CONFLICT
            String depositCode = uniqueDepositCode();
            when(depositService.cancelForUser(eq(USER_ID), eq(depositCode), any()))
                    .thenThrow(new ResponseStatusException(HttpStatus.CONFLICT, "Deposit is already completed"));

            // when
            mockMvc.perform(post("/api/deposits/{depositCode}/cancel", depositCode)
                            .with(asUser())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"reason\": \"Cancel muon\"}"))
                    // then — reason không khớp rule đặc biệt nào → fallback theo HTTP status CONFLICT
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("CONFLICT"));
        }
    }
}
