package com.example.KendyDigital.service.analytics_finance;

public interface AdminReportExportService {
    String exportRevenue();
    byte[] exportRevenueXlsx();
    String exportUsers();
    byte[] exportUsersXlsx();
    String exportOrders();
    byte[] exportOrdersXlsx();
    String exportBank();
    byte[] exportBankXlsx();
    String exportTickets();
    byte[] exportTicketsXlsx();
    String exportAudit();
    byte[] exportAuditXlsx();
}
