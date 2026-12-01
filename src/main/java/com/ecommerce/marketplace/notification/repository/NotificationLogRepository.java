package com.ecommerce.marketplace.notification.repository;

import com.ecommerce.marketplace.notification.model.NotificationChannel;
import com.ecommerce.marketplace.notification.model.NotificationLog;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public interface NotificationLogRepository extends JpaRepository<NotificationLog, UUID> {

    Page<NotificationLog> findByUserIdOrderBySentAtDesc(UUID userId, Pageable pageable);

    @Query("""
        SELECT n FROM NotificationLog n
        WHERE (:channel IS NULL OR n.channel = :channel)
          AND (:search IS NULL OR LOWER(n.title) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%'))
               OR LOWER(n.body) LIKE LOWER(CONCAT('%', CAST(:search AS string), '%')))
        ORDER BY n.sentAt DESC
        """)
    Page<NotificationLog> searchLogs(
        @Param("channel") NotificationChannel channel,
        @Param("search") String search,
        Pageable pageable
    );

    Page<NotificationLog> findByUserIdAndReadAtIsNullOrderBySentAtDesc(UUID userId, Pageable pageable);

    long countByUserIdAndReadAtIsNull(UUID userId);

    java.util.Optional<NotificationLog> findByIdAndUserId(UUID id, UUID userId);

    @org.springframework.data.jpa.repository.Modifying
    @Query("UPDATE NotificationLog n SET n.readAt = :now WHERE n.userId = :userId AND n.readAt IS NULL")
    int markAllRead(@Param("userId") UUID userId, @Param("now") java.time.Instant now);
}
