package com.ecommerce.marketplace.seller.repository;

import com.ecommerce.marketplace.seller.model.Seller;
import com.ecommerce.marketplace.seller.model.SellerStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface SellerRepository extends JpaRepository<Seller, UUID> {

    Optional<Seller> findByUserId(UUID userId);

    boolean existsByGstNumber(String gstNumber);

    Page<Seller> findByStatus(SellerStatus status, Pageable pageable);

    boolean existsByPanNumber(String panNumber);

    long countByStatus(SellerStatus status);

    long countByStatusIn(Collection<SellerStatus> statuses);

    @Query("""
        SELECT s FROM Seller s
        WHERE (:status IS NULL OR s.status = :status)
          AND (:search IS NULL OR LOWER(s.businessName) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%'))
               OR LOWER(COALESCE(s.gstNumber, '')) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%'))
               OR LOWER(COALESCE(s.panNumber, '')) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%')))
        """)
    Page<Seller> searchAdminSellers(
        @Param("status") SellerStatus status,
        @Param("search") String search,
        Pageable pageable
    );
}
