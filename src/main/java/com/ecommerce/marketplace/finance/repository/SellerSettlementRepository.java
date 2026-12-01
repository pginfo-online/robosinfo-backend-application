package com.ecommerce.marketplace.finance.repository;

import com.ecommerce.marketplace.finance.model.SellerSettlement;
import com.ecommerce.marketplace.finance.model.SettlementStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface SellerSettlementRepository extends JpaRepository<SellerSettlement, UUID> {

    List<SellerSettlement> findBySellerIdOrderByPeriodEndDesc(UUID sellerId);

    Page<SellerSettlement> findBySellerIdOrderByPeriodEndDesc(UUID sellerId, Pageable pageable);

    Page<SellerSettlement> findByStatus(SettlementStatus status, Pageable pageable);

    @Query("""
        SELECT s FROM SellerSettlement s
        WHERE (:status IS NULL OR s.status = :status)
          AND (:sellerId IS NULL OR s.sellerId = :sellerId)
        ORDER BY s.createdAt DESC
        """)
    Page<SellerSettlement> searchSettlements(
        @Param("status") SettlementStatus status,
        @Param("sellerId") UUID sellerId,
        Pageable pageable
    );

    @Query("SELECT COALESCE(SUM(s.netAmountPaisa), 0) FROM SellerSettlement s WHERE s.status = :status")
    long sumNetAmountPaisaByStatus(@Param("status") SettlementStatus status);
}
