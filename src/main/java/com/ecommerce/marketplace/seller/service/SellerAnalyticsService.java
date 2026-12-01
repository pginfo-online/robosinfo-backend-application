package com.ecommerce.marketplace.seller.service;

import com.ecommerce.marketplace.seller.dto.SellerDashboardMetricsResponse;
import com.ecommerce.marketplace.seller.dto.SellerSalesAnalyticsResponse;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Seller-scoped metrics computed with SQL aggregates. Every figure comes from the database;
 * a metric with no underlying data is returned as null (shown as "—"), never invented.
 *
 * "Sales" = order items of this seller that are not cancelled, on orders whose payment is captured
 * (PAID, PROCESSING, SHIPPED, DELIVERED). Day boundaries use Asia/Kolkata.
 */
@Service
@RequiredArgsConstructor
public class SellerAnalyticsService {

    public static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final Duration DISPATCH_SLA = Duration.ofHours(48);

    private static final String SALE_ITEMS = """
        FROM order_schema.order_items oi
        JOIN order_schema.orders o ON o.id = oi.order_id
        WHERE oi.seller_id = :sellerId
          AND oi.status <> 'CANCELLED'
          AND o.status IN ('PAID', 'PROCESSING', 'SHIPPED', 'DELIVERED')
          AND oi.created_at >= :from AND oi.created_at < :to
        """;

    private final EntityManager em;

    @Transactional(readOnly = true)
    public SellerDashboardMetricsResponse getDashboardMetrics(UUID sellerId) {
        LocalDate today = LocalDate.now(IST);
        Instant startOfToday = today.atStartOfDay(IST).toInstant();
        Instant startOfMonth = today.withDayOfMonth(1).atStartOfDay(IST).toInstant();
        Instant tomorrow = today.plusDays(1).atStartOfDay(IST).toInstant();

        Object[] todayRow = salesTotals(sellerId, startOfToday, tomorrow);
        Object[] monthRow = salesTotals(sellerId, startOfMonth, tomorrow);
        long monthOrders = toLong(monthRow[2]);

        long pending = scalar("""
            SELECT COUNT(*) FROM order_schema.order_items oi
            JOIN order_schema.orders o ON o.id = oi.order_id
            WHERE oi.seller_id = :sellerId
              AND oi.status IN ('CREATED', 'CONFIRMED', 'PROCESSING')
              AND o.status IN ('PAID', 'PROCESSING')
            """, sellerId);

        long lowStock = scalar("""
            SELECT COUNT(*) FROM inventory_schema.inventory i
            WHERE i.seller_id = :sellerId
              AND (i.physical_qty - i.reserved_qty - i.damaged_qty) <= COALESCE(i.safety_buffer, 10)
            """, sellerId);

        long activeListings = scalar(
            "SELECT COUNT(*) FROM catalog_schema.seller_listings l WHERE l.seller_id = :sellerId AND l.is_active = true",
            sellerId);

        Object[] ratingRow = (Object[]) em.createNativeQuery("""
            SELECT AVG(r.rating), COUNT(*) FROM review_schema.reviews r
            WHERE r.seller_id = :sellerId AND r.status = 'APPROVED'
            """).setParameter("sellerId", sellerId).getSingleResult();
        BigDecimal rating = toLong(ratingRow[1]) == 0 ? null
            : new BigDecimal(ratingRow[0].toString()).setScale(2, RoundingMode.HALF_UP);

        return SellerDashboardMetricsResponse.builder()
            .todaySalesPaisa(toLong(todayRow[0]))
            .todayOrdersCount((int) toLong(todayRow[2]))
            .monthSalesPaisa(toLong(monthRow[0]))
            .pendingOrdersCount((int) pending)
            .lowStockAlertCount((int) lowStock)
            .totalActiveListings((int) activeListings)
            .rating(rating)
            .slaDispatchRatePercent(dispatchSlaPercent(sellerId, today.minusDays(29).atStartOfDay(IST).toInstant(), tomorrow))
            .averageOrderValuePaisa(monthOrders == 0 ? null : (double) Math.round((double) toLong(monthRow[0]) / monthOrders))
            .build();
    }

    @Transactional(readOnly = true)
    public SellerSalesAnalyticsResponse getSalesAnalytics(UUID sellerId, String range) {
        int days = switch (range == null ? "30d" : range.toLowerCase()) {
            case "7d" -> 7;
            case "90d" -> 90;
            case "1y" -> 365;
            default -> 30;
        };
        LocalDate end = LocalDate.now(IST);
        LocalDate start = end.minusDays(days - 1L);
        Instant from = start.atStartOfDay(IST).toInstant();
        Instant to = end.plusDays(1).atStartOfDay(IST).toInstant();

        Object[] totals = salesTotals(sellerId, from, to);
        long revenue = toLong(totals[0]);
        long orders = toLong(totals[2]);
        long itemCount = toLong(totals[1]);

        // timeline, zero-filled per day
        Map<String, long[]> byDay = new LinkedHashMap<>();
        for (LocalDate d = start; !d.isAfter(end); d = d.plusDays(1)) byDay.put(d.toString(), new long[]{0, 0});
        for (Object r : bind(em.createNativeQuery("""
                SELECT CAST(timezone('Asia/Kolkata', oi.created_at) AS date) AS d,
                       COALESCE(SUM(oi.total_paisa), 0), COUNT(DISTINCT oi.order_id)
                """ + SALE_ITEMS + " GROUP BY d ORDER BY d"), sellerId, from, to).getResultList()) {
            Object[] row = (Object[]) r;
            long[] slot = byDay.get(row[0].toString());
            if (slot != null) {
                slot[0] = toLong(row[1]);
                slot[1] = toLong(row[2]);
            }
        }
        List<SellerSalesAnalyticsResponse.SalesDataPoint> timeline = new ArrayList<>();
        byDay.forEach((d, v) -> timeline.add(SellerSalesAnalyticsResponse.SalesDataPoint.builder()
            .date(d).salesPaisa(v[0]).ordersCount((int) v[1]).build()));

        List<SellerSalesAnalyticsResponse.TopProductMetric> top = new ArrayList<>();
        for (Object r : bind(em.createNativeQuery("""
                SELECT oi.variant_id, MAX(pv.sku), MAX(p.title), CAST(MAX(CAST(p.id AS text)) AS text),
                       COALESCE(SUM(oi.qty), 0), COALESCE(SUM(oi.total_paisa), 0)
                FROM order_schema.order_items oi
                JOIN order_schema.orders o ON o.id = oi.order_id
                LEFT JOIN catalog_schema.product_variants pv ON pv.id = oi.variant_id
                LEFT JOIN catalog_schema.products p ON p.id = pv.product_id
                WHERE oi.seller_id = :sellerId
                  AND oi.status <> 'CANCELLED'
                  AND o.status IN ('PAID', 'PROCESSING', 'SHIPPED', 'DELIVERED')
                  AND oi.created_at >= :from AND oi.created_at < :to
                GROUP BY oi.variant_id
                ORDER BY 6 DESC
                LIMIT 5
                """), sellerId, from, to).getResultList()) {
            Object[] row = (Object[]) r;
            top.add(SellerSalesAnalyticsResponse.TopProductMetric.builder()
                .variantId(toUuid(row[0]))
                .sku(row[1] != null ? row[1].toString() : null)
                .title(row[2] != null ? row[2].toString() : null)
                .productId(toUuid(row[3]))
                .unitsSold((int) toLong(row[4]))
                .revenuePaisa(toLong(row[5]))
                .build());
        }

        List<SellerSalesAnalyticsResponse.CategoryRevenueMetric> categories = new ArrayList<>();
        for (Object r : bind(em.createNativeQuery("""
                SELECT COALESCE(c.name, 'Uncategorised'), COALESCE(SUM(oi.total_paisa), 0)
                FROM order_schema.order_items oi
                JOIN order_schema.orders o ON o.id = oi.order_id
                LEFT JOIN catalog_schema.product_variants pv ON pv.id = oi.variant_id
                LEFT JOIN catalog_schema.products p ON p.id = pv.product_id
                LEFT JOIN catalog_schema.categories c ON c.id = p.category_id
                WHERE oi.seller_id = :sellerId
                  AND oi.status <> 'CANCELLED'
                  AND o.status IN ('PAID', 'PROCESSING', 'SHIPPED', 'DELIVERED')
                  AND oi.created_at >= :from AND oi.created_at < :to
                GROUP BY 1 ORDER BY 2 DESC
                """), sellerId, from, to).getResultList()) {
            Object[] row = (Object[]) r;
            long catRevenue = toLong(row[1]);
            categories.add(SellerSalesAnalyticsResponse.CategoryRevenueMetric.builder()
                .categoryName(row[0].toString())
                .revenuePaisa(catRevenue)
                .sharePercentage(revenue == 0 ? 0.0 : round1(100.0 * catRevenue / revenue))
                .build());
        }

        int[] stars = new int[6];
        long ratingSum = 0;
        int reviewCount = 0;
        for (Object r : em.createNativeQuery("""
                SELECT r.rating, COUNT(*) FROM review_schema.reviews r
                WHERE r.seller_id = :sellerId AND r.status = 'APPROVED'
                GROUP BY r.rating
                """).setParameter("sellerId", sellerId).getResultList()) {
            Object[] row = (Object[]) r;
            int star = (int) toLong(row[0]);
            int count = (int) toLong(row[1]);
            if (star >= 1 && star <= 5) stars[star] = count;
            ratingSum += (long) star * count;
            reviewCount += count;
        }

        long returns = toLong(bind(em.createNativeQuery("""
                SELECT COUNT(*) FROM order_schema.return_requests rr
                WHERE rr.seller_id = :sellerId AND rr.created_at >= :from AND rr.created_at < :to
                """), sellerId, from, to).getSingleResult());

        return SellerSalesAnalyticsResponse.builder()
            .totalRevenuePaisa(revenue)
            .totalOrders((int) orders)
            .averageOrderValuePaisa(orders == 0 ? null : (double) Math.round((double) revenue / orders))
            .returnRatePercent(itemCount == 0 ? null : round1(100.0 * returns / itemCount))
            .timeline(timeline)
            .topProducts(top)
            .categoryDistribution(categories)
            .ratingBreakdown(SellerSalesAnalyticsResponse.RatingBreakdown.builder()
                .fiveStar(stars[5]).fourStar(stars[4]).threeStar(stars[3]).twoStar(stars[2]).oneStar(stars[1])
                .averageRating(reviewCount == 0 ? null : round1((double) ratingSum / reviewCount))
                .totalReviews(reviewCount)
                .build())
            .build();
    }

    /** [revenuePaisa, itemCount, distinctOrders] */
    private Object[] salesTotals(UUID sellerId, Instant from, Instant to) {
        return (Object[]) bind(em.createNativeQuery(
            "SELECT COALESCE(SUM(oi.total_paisa), 0), COUNT(*), COUNT(DISTINCT oi.order_id) " + SALE_ITEMS),
            sellerId, from, to).getSingleResult();
    }

    /** Share of items shipped in the window that left within 48h of the order being placed; null if none shipped. */
    private Double dispatchSlaPercent(UUID sellerId, Instant from, Instant to) {
        Object[] row = (Object[]) bind(em.createNativeQuery("""
                SELECT COUNT(*), COUNT(*) FILTER (WHERE oi.shipped_at - o.created_at <= make_interval(hours => :slaHours))
                FROM order_schema.order_items oi
                JOIN order_schema.orders o ON o.id = oi.order_id
                WHERE oi.seller_id = :sellerId AND oi.shipped_at IS NOT NULL
                  AND oi.shipped_at >= :from AND oi.shipped_at < :to
                """), sellerId, from, to)
            .setParameter("slaHours", (int) DISPATCH_SLA.toHours())
            .getSingleResult();
        long shipped = toLong(row[0]);
        return shipped == 0 ? null : round1(100.0 * toLong(row[1]) / shipped);
    }

    private long scalar(String sql, UUID sellerId) {
        return toLong(em.createNativeQuery(sql).setParameter("sellerId", sellerId).getSingleResult());
    }

    private static Query bind(Query q, UUID sellerId, Instant from, Instant to) {
        return q.setParameter("sellerId", sellerId)
            .setParameter("from", Timestamp.from(from))
            .setParameter("to", Timestamp.from(to));
    }

    private static long toLong(Object o) {
        if (o == null) return 0L;
        if (o instanceof Number n) return n.longValue();
        return new BigDecimal(o.toString()).longValue();
    }

    private static UUID toUuid(Object o) {
        if (o == null) return null;
        return o instanceof UUID u ? u : UUID.fromString(o.toString());
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }
}
