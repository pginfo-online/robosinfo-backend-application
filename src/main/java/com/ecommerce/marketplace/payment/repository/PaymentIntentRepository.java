package com.ecommerce.marketplace.payment.repository;

import com.ecommerce.marketplace.payment.model.PaymentIntent;
import com.ecommerce.marketplace.payment.model.PaymentStatus;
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
public interface PaymentIntentRepository extends JpaRepository<PaymentIntent, UUID> {

    Optional<PaymentIntent> findByRazorpayOrderId(String razorpayOrderId);

    Optional<PaymentIntent> findByIdempotencyKey(UUID idempotencyKey);

    List<PaymentIntent> findByOrderId(UUID orderId);

    long countByStatus(PaymentStatus status);

    @Query("SELECT COALESCE(SUM(p.amountPaisa), 0) FROM PaymentIntent p WHERE p.status = :status")
    long sumAmountPaisaByStatus(@Param("status") PaymentStatus status);

    @Query("""
        SELECT p FROM PaymentIntent p
        WHERE (:status IS NULL OR p.status = :status)
          AND (:orderId IS NULL OR p.orderId = :orderId)
          AND (:search IS NULL OR LOWER(COALESCE(p.razorpayOrderId, '')) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%'))
               OR LOWER(COALESCE(p.razorpayPaymentId, '')) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%')))
        """)
    Page<PaymentIntent> searchPayments(
        @Param("status") PaymentStatus status,
        @Param("orderId") UUID orderId,
        @Param("search") String search,
        Pageable pageable
    );
}
