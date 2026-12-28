package com.example.KendyDigital.controller;

import com.example.KendyDigital.service.analytics_finance.AdminDashboardAnalyticsService;
import com.example.KendyDigital.service.analytics_finance.AdminReportExportService;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
public class AdminAnalyticsController {
    private final AdminDashboardAnalyticsService dashboardAnalyticsService;
    private final AdminReportExportService reportExportService;

    public AdminAnalyticsController(AdminDashboardAnalyticsService dashboardAnalyticsService,
            AdminReportExportService reportExportService) {
        this.dashboardAnalyticsService = dashboardAnalyticsService;
        this.reportExportService = reportExportService;
    }

    @GetMapping("/api/admin/dashboard/summary")
    public Map<String, Object> dashboardSummary() {
        return dashboardAnalyticsService.dashboardSummary();
    }

    @GetMapping("/api/admin/dashboard/revenue-chart")
    public List<Map<String, Object>> revenueChart(@RequestParam(required = false) Integer days) {
        return dashboardAnalyticsService.revenueChart(days);
    }

    @GetMapping("/api/admin/dashboard/user-activity")
    public Map<String, Object> userActivity() {
        return dashboardAnalyticsService.userActivity();
    }

    @GetMapping("/api/admin/dashboard/service-performance")
    public List<Map<String, Object>> servicePerformance(@RequestParam(required = false) Integer limit) {
        return dashboardAnalyticsService.servicePerformance(limit);
    }

    @GetMapping("/api/admin/reports/revenue/export")
    public ResponseEntity<?> exportRevenue(@RequestParam(required = false) String format) {
        if ("xlsx".equalsIgnoreCase(format)) {
            byte[] data = reportExportService.exportRevenueXlsx();
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"revenue.xlsx\"")
                    .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                    .body(data);
        }
        return csv("revenue.csv", reportExportService.exportRevenue());
    }

    @GetMapping("/api/admin/reports/users/export")
    public ResponseEntity<?> exportUsers(@RequestParam(required = false) String format) {
        if ("xlsx".equalsIgnoreCase(format)) {
            byte[] data = reportExportService.exportUsersXlsx();
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"users.xlsx\"")
                    .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                    .body(data);
        }
        return csv("users.csv", reportExportService.exportUsers());
    }

    @GetMapping("/api/admin/reports/orders/export")
    public ResponseEntity<?> exportOrders(@RequestParam(required = false) String format) {
        if ("xlsx".equalsIgnoreCase(format)) {
            byte[] data = reportExportService.exportOrdersXlsx();
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"orders.xlsx\"")
                    .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                    .body(data);
        }
        return csv("orders.csv", reportExportService.exportOrders());
    }

    @GetMapping("/api/admin/reports/bank/export")
    public ResponseEntity<?> exportBank(@RequestParam(required = false) String format) {
        if ("xlsx".equalsIgnoreCase(format)) {
            byte[] data = reportExportService.exportBankXlsx();
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"bank-transactions.xlsx\"")
                    .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                    .body(data);
        }
        return csv("bank-transactions.csv", reportExportService.exportBank());
    }

    @GetMapping("/api/admin/reports/tickets/export")
    public ResponseEntity<?> exportTickets(@RequestParam(required = false) String format) {
        if ("xlsx".equalsIgnoreCase(format)) {
            byte[] data = reportExportService.exportTicketsXlsx();
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"tickets.xlsx\"")
                    .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                    .body(data);
        }
        return csv("tickets.csv", reportExportService.exportTickets());
    }

    @GetMapping("/api/admin/audit-logs/export")
    public ResponseEntity<?> exportAudit(@RequestParam(required = false) String format) {
        if ("xlsx".equalsIgnoreCase(format)) {
            byte[] data = reportExportService.exportAuditXlsx();
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"audit-logs.xlsx\"")
                    .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                    .body(data);
        }
        return csv("audit-logs.csv", reportExportService.exportAudit());
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private ResponseEntity<String> csv(String fileName, String body) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + fileName + "\"")
                .contentType(MediaType.parseMediaType("text/csv"))
                .body(body);
    }
}
