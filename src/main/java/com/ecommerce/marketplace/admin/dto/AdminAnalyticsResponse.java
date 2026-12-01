package com.ecommerce.marketplace.admin.dto;

import lombok.*;

import java.util.List;
import java.util.Map;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AdminAnalyticsResponse {
    private Long grossSalesPaisa;
    private Long netSalesPaisa;
    private Long totalDiscountsPaisa;
    private Long totalTaxPaisa;
    private Long totalShippingPaisa;
    private Long totalRefundsPaisa;
    private Long totalOrders;
    private Long newCustomers;
    private Double averageOrderValuePaisa;

    private List<TimeSeriesPoint> revenueTrend;
    private Map<String, Long> ordersByStatus;
    private Map<String, Long> paymentsByStatus;
    private List<TopProductMetric> topProducts;
    private List<TopSellerMetric> topSellers;

    private Long lowStockCount;
    private Long outOfStockCount;

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class TimeSeriesPoint {
        private String date;
        private Long revenuePaisa;
        private Long orderCount;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class TopProductMetric {
        private String title;
        private String sku;
        private Long unitsSold;
        private Long revenuePaisa;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class TopSellerMetric {
        private String sellerId;
        private String businessName;
        private Long orderItemsCount;
        private Long revenuePaisa;
    }
}
