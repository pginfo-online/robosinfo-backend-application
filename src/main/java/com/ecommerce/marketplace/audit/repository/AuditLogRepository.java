package com.ecommerce.marketplace.audit.repository;

import com.ecommerce.marketplace.audit.model.AuditLog;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Repository
public interface AuditLogRepository extends JpaRepository<AuditLog, UUID> {

    List<AuditLog> findByTargetTypeAndTargetIdOrderByCreatedAtDesc(String targetType, UUID targetId);

    Page<AuditLog> findByCorrelationIdOrderByCreatedAtDesc(UUID correlationId, Pageable pageable);

    @Query("""
        SELECT a FROM AuditLog a
        WHERE (:action IS NULL OR LOWER(a.action) LIKE LOWER(CONCAT('%', CAST(:action AS string), '%')))
          AND (:targetType IS NULL OR UPPER(a.targetType) = UPPER(CAST(:targetType AS string)))
          AND (:actorId IS NULL OR a.actorId = :actorId)
          AND (CAST(:from AS timestamp) IS NULL OR a.createdAt >= :from)
          AND (CAST(:to AS timestamp) IS NULL OR a.createdAt <= :to)
        ORDER BY a.createdAt DESC
        """)
    Page<AuditLog> searchAuditLogs(
        @Param("action") String action,
        @Param("targetType") String targetType,
        @Param("actorId") UUID actorId,
        @Param("from") Instant from,
        @Param("to") Instant to,
        Pageable pageable
    );
}
