package com.ecommerce.marketplace.order.repository;

import com.ecommerce.marketplace.order.model.Order;
import com.ecommerce.marketplace.order.model.OrderStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface OrderRepository extends JpaRepository<Order, UUID> {

    Optional<Order> findByOrderNumber(String orderNumber);

    Optional<Order> findByIdempotencyKey(UUID idempotencyKey);

    Page<Order> findByCustomerIdOrderByCreatedAtDesc(UUID customerId, Pageable pageable);

    Page<Order> findByStatus(OrderStatus status, Pageable pageable);

    long countByStatus(OrderStatus status);

    @Query("SELECT COALESCE(SUM(o.totalPaisa), 0) FROM Order o WHERE o.status IN :statuses")
    long sumTotalPaisaByStatusIn(@Param("statuses") Collection<OrderStatus> statuses);

    @Query("SELECT o.status, COUNT(o) FROM Order o GROUP BY o.status")
    List<Object[]> countGroupedByStatus();

    @Query("""
        SELECT o.customerId, COUNT(o),
               COALESCE(SUM(CASE WHEN o.status <> com.ecommerce.marketplace.order.model.OrderStatus.CANCELLED THEN o.totalPaisa ELSE 0L END), 0L)
        FROM Order o
        WHERE o.customerId IN :customerIds
        GROUP BY o.customerId
        """)
    List<Object[]> summarizeCustomerOrderStats(@Param("customerIds") Collection<UUID> customerIds);

    @Query("""
        SELECT o FROM Order o
        WHERE (:status IS NULL OR o.status = :status)
          AND (:customerId IS NULL OR o.customerId = :customerId)
          AND (CAST(:from AS timestamp) IS NULL OR o.createdAt >= :from)
          AND (CAST(:to AS timestamp) IS NULL OR o.createdAt <= :to)
          AND (:search IS NULL OR LOWER(o.orderNumber) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%')))
        """)
    Page<Order> searchAdminOrders(
        @Param("status") OrderStatus status,
        @Param("customerId") UUID customerId,
        @Param("from") Instant from,
        @Param("to") Instant to,
        @Param("search") String search,
        Pageable pageable
    );

    @Query("""
        SELECT o FROM Order o
        WHERE (CAST(:from AS timestamp) IS NULL OR o.createdAt >= :from)
          AND (CAST(:to AS timestamp) IS NULL OR o.createdAt <= :to)
        ORDER BY o.createdAt ASC
        """)
    List<Order> findOrdersInRange(@Param("from") Instant from, @Param("to") Instant to);
}
