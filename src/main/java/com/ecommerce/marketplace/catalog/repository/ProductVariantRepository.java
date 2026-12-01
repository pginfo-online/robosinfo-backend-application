package com.ecommerce.marketplace.catalog.repository;

import com.ecommerce.marketplace.catalog.model.ProductVariant;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface ProductVariantRepository extends JpaRepository<ProductVariant, UUID> {

    List<ProductVariant> findByProductId(UUID productId);

    Optional<ProductVariant> findBySku(String sku);
    Optional<ProductVariant> findFirstBySkuIgnoreCase(String sku);

    boolean existsBySku(String sku);
}
