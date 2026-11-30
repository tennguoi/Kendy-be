package com.example.KendyDigital.service.analytics_finance.impl;

import com.example.KendyDigital.repository.AuditLogRepository;
import com.example.KendyDigital.repository.BankTransactionRepository;
import com.example.KendyDigital.repository.OrderRepository;
import com.example.KendyDigital.repository.TicketRepository;
import com.example.KendyDigital.repository.UserAccountRepository;
import com.example.KendyDigital.service.analytics_finance.AdminFinanceReportService;
import com.example.KendyDigital.service.analytics_finance.AdminReportExportService;
import com.example.KendyDigital.service.analytics_finance.export.ReportExportService;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AdminReportExportServiceImpl implements AdminReportExportService {
    private final UserAccountRepository userAccountRepository;
    private final OrderRepository orderRepository;
    private final BankTransactionRepository bankTransactionRepository;
    private final TicketRepository ticketRepository;
    private final AuditLogRepository auditLogRepository;
    private final AdminFinanceReportService financeReportService;
    private final ReportExportService reportExportService;

    public AdminReportExportServiceImpl(UserAccountRepository userAccountRepository,
            OrderRepository orderRepository,
            BankTransactionRepository bankTransactionRepository,
            TicketRepository ticketRepository,
            AuditLogRepository auditLogRepository,
            AdminFinanceReportService financeReportService,
            ReportExportService reportExportService) {
        this.userAccountRepository = userAccountRepository;
        this.orderRepository = orderRepository;
        this.bankTransactionRepository = bankTransactionRepository;
        this.ticketRepository = ticketRepository;
        this.auditLogRepository = auditLogRepository;
        this.financeReportService = financeReportService;
        this.reportExportService = reportExportService;
    }

    @Transactional(readOnly = true)
    public String exportRevenue() {
        var report = financeReportService.getRevenueReport();
        return reportExportService.exportRevenueCsv(report);
    }

    @Transactional(readOnly = true)
    public byte[] exportRevenueXlsx() {
        var report = financeReportService.getRevenueReport();
        return reportExportService.exportRevenueXlsx(report);
    }

    @Transactional(readOnly = true)
    public String exportUsers() {
        return reportExportService.exportUsersCsv(loadAll(userAccountRepository::findAllByOrderByCreatedAtDesc));
    }

    @Transactional(readOnly = true)
    public byte[] exportUsersXlsx() {
        return reportExportService.exportUsersXlsx(loadAll(userAccountRepository::findAllByOrderByCreatedAtDesc));
    }

    @Transactional(readOnly = true)
    public String exportOrders() {
        return reportExportService.exportOrdersCsv(loadAll(orderRepository::findAllByOrderByCreatedAtDesc));
    }

    @Transactional(readOnly = true)
    public byte[] exportOrdersXlsx() {
        return reportExportService.exportOrdersXlsx(loadAll(orderRepository::findAllByOrderByCreatedAtDesc));
    }

    @Transactional(readOnly = true)
    public String exportBank() {
        return reportExportService.exportBankTransactionsCsv(loadAll(bankTransactionRepository::findAllByOrderByReceivedAtDesc));
    }

    @Transactional(readOnly = true)
    public byte[] exportBankXlsx() {
        return reportExportService.exportBankTransactionsXlsx(loadAll(bankTransactionRepository::findAllByOrderByReceivedAtDesc));
    }

    @Transactional(readOnly = true)
    public String exportTickets() {
        return reportExportService.exportTicketsCsv(loadAll(ticketRepository::findAllByOrderByCreatedAtDesc));
    }

    @Transactional(readOnly = true)
    public byte[] exportTicketsXlsx() {
        return reportExportService.exportTicketsXlsx(loadAll(ticketRepository::findAllByOrderByCreatedAtDesc));
    }

    @Transactional(readOnly = true)
    public String exportAudit() {
        return reportExportService.exportAuditLogsCsv(loadAll(auditLogRepository::findAllByOrderByCreatedAtDesc));
    }

    @Transactional(readOnly = true)
    public byte[] exportAuditXlsx() {
        return reportExportService.exportAuditLogsXlsx(loadAll(auditLogRepository::findAllByOrderByCreatedAtDesc));
    }

    private <T> List<T> loadAll(Function<Pageable, List<T>> loader) {
        final int batchSize = 500;
        List<T> results = new ArrayList<>();
        for (int pageNumber = 0; ; pageNumber++) {
            List<T> batch = loader.apply(PageRequest.of(pageNumber, batchSize));
            results.addAll(batch);
            if (batch.size() < batchSize) {
                return results;
            }
        }
    }
}
