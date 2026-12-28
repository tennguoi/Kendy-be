package com.example.KendyDigital.service.analytics_finance;

import java.util.List;
import java.util.Map;

public interface AdminDashboardAnalyticsService {
    Map<String, Object> dashboardSummary();
    List<Map<String, Object>> revenueChart(Integer days);
    Map<String, Object> userActivity();
    List<Map<String, Object>> servicePerformance(Integer limit);
}
