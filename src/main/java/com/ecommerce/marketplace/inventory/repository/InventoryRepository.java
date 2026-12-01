package com.ecommerce.marketplace.inventory.repository;

import com.ecommerce.marketplace.inventory.model.Inventory;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface InventoryRepository extends JpaRepository<Inventory, UUID> {

    Optional<Inventory> findByVariantIdAndSellerId(UUID variantId, UUID sellerId);

    List<Inventory> findByVariantId(UUID variantId);

    List<Inventory> findBySellerId(UUID sellerId);

    Page<Inventory> findBySellerId(UUID sellerId, Pageable pageable);

    @Query("SELECT COUNT(i) FROM Inventory i WHERE (i.physicalQty - i.reservedQty - i.damagedQty) <= 0")
    long countOutOfStock();

    @Query("SELECT COUNT(i) FROM Inventory i WHERE (i.physicalQty - i.reservedQty - i.damagedQty) > 0 AND (i.physicalQty - i.reservedQty - i.damagedQty) <= COALESCE(i.safetyBuffer, 10)")
    long countLowStock();

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT i FROM Inventory i WHERE i.variantId = :variantId AND i.sellerId = :sellerId")
    Optional<Inventory> findByVariantIdAndSellerIdForUpdate(
        @Param("variantId") UUID variantId,
        @Param("sellerId") UUID sellerId
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT i FROM Inventory i WHERE i.id = :id")
    Optional<Inventory> findByIdForUpdate(@Param("id") UUID id);

    @org.springframework.data.jpa.repository.Query("""
        SELECT i FROM Inventory i
        WHERE i.sellerId = :sellerId
          AND (:status IS NULL
               OR (CAST(:status AS string) = 'OUT_OF_STOCK' AND (i.physicalQty - i.reservedQty - i.damagedQty) <= 0)
               OR (CAST(:status AS string) = 'LOW_STOCK' AND (i.physicalQty - i.reservedQty - i.damagedQty) > 0
                   AND (i.physicalQty - i.reservedQty - i.damagedQty) <= COALESCE(i.safetyBuffer, 10))
               OR (CAST(:status AS string) = 'IN_STOCK'
                   AND (i.physicalQty - i.reservedQty - i.damagedQty) > COALESCE(i.safetyBuffer, 10)))
          AND (:search IS NULL OR EXISTS (SELECT v FROM com.ecommerce.marketplace.catalog.model.ProductVariant v
               WHERE v.id = i.variantId
                 AND (LOWER(v.sku) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%'))
                      OR LOWER(v.product.title) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%')))))
        """)
    org.springframework.data.domain.Page<Inventory> searchSellerStock(
        @org.springframework.data.repository.query.Param("sellerId") UUID sellerId,
        @org.springframework.data.repository.query.Param("status") String status,
        @org.springframework.data.repository.query.Param("search") String search,
        org.springframework.data.domain.Pageable pageable);
}
