package com.ecommerce.marketplace.catalog.repository;

import com.ecommerce.marketplace.catalog.model.SellerListing;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface SellerListingRepository extends JpaRepository<SellerListing, UUID> {

    List<SellerListing> findByVariantIdAndIsActiveTrueOrderBySellingPricePaisaAsc(UUID variantId);

    List<SellerListing> findBySellerId(UUID sellerId);

    Page<SellerListing> findBySellerId(UUID sellerId, Pageable pageable);

    Page<SellerListing> findBySellerIdAndIsActive(UUID sellerId, Boolean isActive, Pageable pageable);

    Optional<SellerListing> findBySellerIdAndVariantId(UUID sellerId, UUID variantId);

    // Buy Box algorithm: lowest active selling price for a variant
    Optional<SellerListing> findFirstByVariantIdAndIsActiveTrueOrderBySellingPricePaisaAsc(UUID variantId);

    @org.springframework.data.jpa.repository.Query("""
        SELECT l FROM SellerListing l
        WHERE l.sellerId = :sellerId
          AND (:isActive IS NULL OR l.isActive = :isActive)
          AND (:productId IS NULL OR EXISTS (SELECT v FROM ProductVariant v WHERE v.id = l.variantId AND v.product.id = :productId))
          AND (:search IS NULL OR EXISTS (SELECT v FROM ProductVariant v WHERE v.id = l.variantId
               AND (LOWER(v.sku) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%'))
                    OR LOWER(v.product.title) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%')))))
        """)
    Page<SellerListing> searchSellerListings(
        @org.springframework.data.repository.query.Param("sellerId") UUID sellerId,
        @org.springframework.data.repository.query.Param("isActive") Boolean isActive,
        @org.springframework.data.repository.query.Param("productId") UUID productId,
        @org.springframework.data.repository.query.Param("search") String search,
        Pageable pageable);
}
