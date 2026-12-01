package com.ecommerce.marketplace.admin.dto;

import lombok.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PlatformSettingsResponse {
    private UUID id;
    private String marketplaceName;
    private String supportEmail;
    private String supportPhone;
    private Integer defaultCommissionBps;
    private BigDecimal defaultTaxRatePercent;
    private Long freeShippingThresholdPaisa;
    private Long standardShippingFeePaisa;
    private Integer defaultReturnWindowDays;
    private Boolean maintenanceMode;
    private String maintenanceMessage;
    private UUID updatedBy;
    private Instant updatedAt;
}
