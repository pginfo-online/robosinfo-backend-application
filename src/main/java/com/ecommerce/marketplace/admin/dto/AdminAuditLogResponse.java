package com.ecommerce.marketplace.admin.dto;

import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AdminAuditLogResponse {
    private UUID id;
    private UUID actorId;
    private String actorRole;
    private String action;
    private String targetType;
    private UUID targetId;
    private String beforeState;
    private String afterState;
    private String reason;
    private String ipAddress;
    private UUID correlationId;
    private Instant createdAt;
}
