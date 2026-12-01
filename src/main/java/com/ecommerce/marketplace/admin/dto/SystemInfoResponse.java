package com.ecommerce.marketplace.admin.dto;

import lombok.*;

import java.time.Instant;
import java.util.List;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SystemInfoResponse {
    private String applicationName;
    private List<String> activeProfiles;
    private String javaVersion;
    private long uptimeSeconds;
    private long maxMemoryMb;
    private long usedMemoryMb;
    private boolean databaseHealthy;
    private boolean redisHealthy;
    private Instant serverTime;
}
