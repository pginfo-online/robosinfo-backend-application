package com.ecommerce.marketplace.admin.dto;

import jakarta.validation.constraints.*;
import lombok.*;

import java.math.BigDecimal;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PlatformSettingsRequest {
    @NotBlank(message = "Marketplace name is required")
    private String marketplaceName;

    @Email(message = "Support email must be valid")
    private String supportEmail;

    private String supportPhone;

    @NotNull
    @Min(0)
    @Max(5000)
    private Integer defaultCommissionBps;

    @NotNull
    @DecimalMin("0.00")
    @DecimalMax("50.00")
    private BigDecimal defaultTaxRatePercent;

    @NotNull
    @Min(0)
    private Long freeShippingThresholdPaisa;

    @NotNull
    @Min(0)
    private Long standardShippingFeePaisa;

    @NotNull
    @Min(0)
    @Max(90)
    private Integer defaultReturnWindowDays;

    @NotNull
    private Boolean maintenanceMode;

    private String maintenanceMessage;
}
