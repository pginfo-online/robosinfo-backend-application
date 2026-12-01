package com.ecommerce.marketplace.catalog.repository;

import com.ecommerce.marketplace.catalog.model.Product;
import com.ecommerce.marketplace.catalog.model.ProductStatus;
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
public interface ProductRepository extends JpaRepository<Product, UUID> {

    Optional<Product> findBySlug(String slug);

    Page<Product> findByStatus(ProductStatus status, Pageable pageable);

    Page<Product> findByCategoryIdAndStatus(UUID categoryId, ProductStatus status, Pageable pageable);

    Page<Product> findByBrandIdAndStatus(UUID brandId, ProductStatus status, Pageable pageable);

    Page<Product> findByCreatedBy(UUID createdBy, Pageable pageable);

    boolean existsBySlug(String slug);

    long countByStatus(ProductStatus status);

    long countByStatusIn(Collection<ProductStatus> statuses);

    @Query("""
        SELECT p FROM Product p
        WHERE (:status IS NULL OR p.status = :status)
          AND (:categoryId IS NULL OR p.categoryId = :categoryId)
          AND (:brandId IS NULL OR p.brandId = :brandId)
          AND (:search IS NULL OR LOWER(p.title) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%'))
               OR LOWER(p.slug) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%')))
        """)
    Page<Product> searchAdminProducts(
        @Param("status") ProductStatus status,
        @Param("categoryId") UUID categoryId,
        @Param("brandId") UUID brandId,
        @Param("search") String search,
        Pageable pageable
    );

    /** Products created by one seller account, filtered in the database so paging stays correct. */
    @Query("""
        SELECT p FROM Product p
        WHERE p.createdBy = :owner
          AND (:status IS NULL OR p.status = :status)
          AND (:search IS NULL
               OR LOWER(p.title) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%'))
               OR EXISTS (SELECT v FROM ProductVariant v WHERE v.product = p
                          AND LOWER(v.sku) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%'))))
        """)
    Page<Product> searchOwned(
        @Param("owner") UUID owner,
        @Param("status") ProductStatus status,
        @Param("search") String search,
        Pageable pageable
    );
}
