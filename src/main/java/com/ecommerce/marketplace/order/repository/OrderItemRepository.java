package com.ecommerce.marketplace.order.repository;

import com.ecommerce.marketplace.order.model.OrderItem;
import com.ecommerce.marketplace.order.model.OrderItemStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface OrderItemRepository extends JpaRepository<OrderItem, UUID> {

    List<OrderItem> findByOrderId(UUID orderId);

    Page<OrderItem> findBySellerIdOrderByCreatedAtDesc(UUID sellerId, Pageable pageable);

    Page<OrderItem> findBySellerIdAndStatus(UUID sellerId, OrderItemStatus status, Pageable pageable);

    List<OrderItem> findBySellerIdAndCreatedAtBetween(UUID sellerId, java.time.Instant from, java.time.Instant to);

    @org.springframework.data.jpa.repository.Query("""
        SELECT oi FROM OrderItem oi JOIN oi.order o
        WHERE oi.sellerId = :sellerId
          AND (:status IS NULL OR oi.status = :status)
          AND (CAST(:from AS timestamp) IS NULL OR oi.createdAt >= :from)
          AND (CAST(:to AS timestamp) IS NULL OR oi.createdAt < :to)
          AND (:search IS NULL
               OR LOWER(o.orderNumber) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%'))
               OR LOWER(CAST(oi.productSnapshot AS string)) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%')))
        """)
    Page<OrderItem> searchSellerItems(
        @org.springframework.data.repository.query.Param("sellerId") UUID sellerId,
        @org.springframework.data.repository.query.Param("status") OrderItemStatus status,
        @org.springframework.data.repository.query.Param("search") String search,
        @org.springframework.data.repository.query.Param("from") java.time.Instant from,
        @org.springframework.data.repository.query.Param("to") java.time.Instant to,
        Pageable pageable);
}
