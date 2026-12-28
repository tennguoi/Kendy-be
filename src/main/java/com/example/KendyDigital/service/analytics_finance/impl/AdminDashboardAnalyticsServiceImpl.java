package com.example.KendyDigital.service.analytics_finance.impl;

import com.example.KendyDigital.model.order.OrderStatus;
import com.example.KendyDigital.model.user.UserStatus;
import com.example.KendyDigital.repository.BankTransactionRepository;
import com.example.KendyDigital.repository.OrderRepository;
import com.example.KendyDigital.repository.TicketRepository;
import com.example.KendyDigital.repository.UserAccountRepository;
import com.example.KendyDigital.repository.WalletTransactionRepository;
import com.example.KendyDigital.service.analytics_finance.AdminDashboardAnalyticsService;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AdminDashboardAnalyticsServiceImpl implements AdminDashboardAnalyticsService {
    private final UserAccountRepository userAccountRepository;
    private final OrderRepository orderRepository;
    private final WalletTransactionRepository walletTransactionRepository;
    private final TicketRepository ticketRepository;
    private final BankTransactionRepository bankTransactionRepository;

    public AdminDashboardAnalyticsServiceImpl(UserAccountRepository userAccountRepository,
            OrderRepository orderRepository,
            WalletTransactionRepository walletTransactionRepository,
            TicketRepository ticketRepository,
            BankTransactionRepository bankTransactionRepository) {
        this.userAccountRepository = userAccountRepository;
        this.orderRepository = orderRepository;
        this.walletTransactionRepository = walletTransactionRepository;
        this.ticketRepository = ticketRepository;
        this.bankTransactionRepository = bankTransactionRepository;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> dashboardSummary() {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("users", userAccountRepository.count());
        response.put("activeUsers", userAccountRepository.countByStatus(UserStatus.ACTIVE));
        response.put("lockedUsers", userAccountRepository.countByStatus(UserStatus.LOCKED));
        response.put("orders", orderRepository.count());
        response.put("processingOrders", orderRepository.countByStatus(OrderStatus.PROCESSING));
        response.put("completedOrders", orderRepository.countByStatus(OrderStatus.COMPLETED));
        response.put("bankTransactions", bankTransactionRepository.count());
        response.put("tickets", ticketRepository.count());
        return response;
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> revenueChart(Integer days) {
        int normalizedDays = days == null ? 14 : Math.max(1, Math.min(days, 90));
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        LocalDate firstDay = today.minusDays(normalizedDays - 1L);
        java.time.Instant from = firstDay.atStartOfDay().toInstant(ZoneOffset.UTC);
        java.time.Instant to = today.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC);

        Map<LocalDate, java.math.BigDecimal> depositsByDay = walletTransactionRepository.sumDepositsByDay(from, to)
                .stream()
                .collect(Collectors.toMap(
                        row -> toLocalDate(row[0]),
                        row -> toBigDecimal(row[1])));
        Map<LocalDate, Map<String, java.math.BigDecimal>> ordersByDay = new LinkedHashMap<>();
        for (Object[] row : orderRepository.sumRevenueByDay(from, to)) {
            ordersByDay.computeIfAbsent(toLocalDate(row[0]), ignored -> new LinkedHashMap<>())
                    .put(String.valueOf(row[1]), toBigDecimal(row[2]));
        }

        List<Map<String, Object>> rows = new ArrayList<>(normalizedDays);
        for (int i = normalizedDays - 1; i >= 0; i--) {
            LocalDate date = today.minusDays(i);
            Map<String, java.math.BigDecimal> orderTotals = ordersByDay.getOrDefault(date, Map.of());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("date", date.toString());
            row.put("depositVolume", depositsByDay.getOrDefault(date, java.math.BigDecimal.ZERO));
            row.put("grossRevenue", orderTotals.getOrDefault(OrderStatus.COMPLETED.name(), java.math.BigDecimal.ZERO));
            row.put("refunds", orderTotals.getOrDefault(OrderStatus.REFUNDED.name(), java.math.BigDecimal.ZERO));
            rows.add(row);
        }
        return rows;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> userActivity() {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("newUsersToday", userAccountRepository.countByCreatedAtGreaterThanEqual(
                LocalDate.now(ZoneOffset.UTC).atStartOfDay().toInstant(ZoneOffset.UTC)));
        response.put("activeUsers", userAccountRepository.countByStatus(UserStatus.ACTIVE));
        response.put("lockedUsers", userAccountRepository.countByStatus(UserStatus.LOCKED));
        response.put("pendingVerifyUsers", userAccountRepository.countByStatus(UserStatus.PENDING_VERIFY));
        return response;
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> servicePerformance(Integer limit) {
        return orderRepository.servicePerformance(page(limit))
                .stream()
                .map(row -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("serviceId", row[0]);
                    item.put("serviceName", row[1]);
                    item.put("orderCount", row[2]);
                    item.put("revenue", row[3]);
                    return item;
                })
                .toList();
    }

    private LocalDate toLocalDate(Object value) {
        if (value instanceof java.sql.Date date) return date.toLocalDate();
        if (value instanceof LocalDate date) return date;
        return LocalDate.parse(String.valueOf(value));
    }

    private java.math.BigDecimal toBigDecimal(Object value) {
        if (value instanceof java.math.BigDecimal decimal) return decimal;
        return new java.math.BigDecimal(String.valueOf(value));
    }

    private PageRequest page(Integer limit) {
        int normalizedLimit = limit == null ? 100 : Math.max(1, Math.min(limit, 500));
        return PageRequest.of(0, normalizedLimit);
    }
}
