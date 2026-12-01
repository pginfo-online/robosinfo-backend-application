package com.ecommerce.marketplace.admin.dto;

import lombok.*;

import java.util.List;
import java.util.Map;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AdminMetricsOverviewResponse {
    private Long gmvPaisa;
    private Long totalOrders;
    private Long pendingOrders;
    private Long completedOrders;
    private Long cancelledOrders;
    private Map<String, Long> ordersByStatus;

    private Long totalSellers;
    private Long verifiedSellers;
    private Long pendingSellers;

    private Long totalProducts;
    private Long approvedProducts;
    private Long pendingProducts;

    private Long totalCustomers;
    private Long openTickets;
    private Long escalatedTickets;
    private Long totalReturns;

    private Long capturedPaymentsCount;
    private Long capturedPaymentsPaisa;
    private Long failedPaymentsCount;
    private Long pendingPaymentsCount;

    private Long totalRefundsCount;
    private Long totalRefundsPaisa;

    private Long lowStockCount;
    private Long outOfStockCount;

    private List<AdminOrderResponse> recentOrders;
    private List<AdminAuditLogResponse> recentActivities;
}
