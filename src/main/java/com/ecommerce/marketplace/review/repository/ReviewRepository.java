package com.ecommerce.marketplace.review.repository;

import com.ecommerce.marketplace.review.model.Review;
import com.ecommerce.marketplace.review.model.ReviewStatus;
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
public interface ReviewRepository extends JpaRepository<Review, UUID> {

    Optional<Review> findByOrderItemId(UUID orderItemId);

    Page<Review> findByProductIdAndStatus(UUID productId, ReviewStatus status, Pageable pageable);

    List<Review> findByProductIdAndStatus(UUID productId, ReviewStatus status);

    Page<Review> findByCustomerId(UUID customerId, Pageable pageable);

    Page<Review> findBySellerId(UUID sellerId, Pageable pageable);

    @Query("""
        SELECT r FROM Review r
        WHERE (:status IS NULL OR r.status = :status)
          AND (:rating IS NULL OR r.rating = :rating)
          AND (:search IS NULL OR LOWER(COALESCE(r.title, '')) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%'))
               OR LOWER(COALESCE(r.comment, '')) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%')))
        """)
    Page<Review> searchAdminReviews(
        @Param("status") ReviewStatus status,
        @Param("rating") Integer rating,
        @Param("search") String search,
        Pageable pageable
    );

    @Query("SELECT AVG(r.rating) FROM Review r WHERE r.productId = :productId AND r.status = 'APPROVED'")
    Double getAverageRatingByProductId(UUID productId);

    @Query("SELECT COUNT(r) FROM Review r WHERE r.productId = :productId AND r.status = 'APPROVED'")
    Long countByProductId(UUID productId);

    Page<Review> findBySellerIdAndSellerResponseIsNull(UUID sellerId, Pageable pageable);
}
