package com.ecommerce.marketplace.payment.repository;

import com.ecommerce.marketplace.payment.model.Refund;
import com.ecommerce.marketplace.payment.model.RefundStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface RefundRepository extends JpaRepository<Refund, UUID> {

    List<Refund> findByOrderId(UUID orderId);

    Optional<Refund> findByIdempotencyKey(UUID idempotencyKey);

    Page<Refund> findByStatus(RefundStatus status, Pageable pageable);

    long countByStatus(RefundStatus status);

    @Query("SELECT COALESCE(SUM(r.amountPaisa), 0) FROM Refund r WHERE r.status = :status")
    long sumAmountPaisaByStatus(@Param("status") RefundStatus status);
}
