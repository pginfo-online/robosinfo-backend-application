package com.ecommerce.marketplace.admin.model;

import com.ecommerce.marketplace.common.audit.BaseEntity;
import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.util.UUID;

@Entity
@Table(name = "platform_settings", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PlatformSettings extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "setting_key", nullable = false, unique = true, length = 50)
    @Builder.Default
    private String settingKey = "DEFAULT";

    @Column(name = "marketplace_name", nullable = false)
    @Builder.Default
    private String marketplaceName = "Robo Info Marketplace";

    @Column(name = "support_email")
    private String supportEmail;

    @Column(name = "support_phone", length = 30)
    private String supportPhone;

    @Column(name = "default_commission_bps", nullable = false)
    @Builder.Default
    private Integer defaultCommissionBps = 1000;

    @Column(name = "default_tax_rate_percent", nullable = false, precision = 5, scale = 2)
    @Builder.Default
    private BigDecimal defaultTaxRatePercent = BigDecimal.valueOf(18.00);

    @Column(name = "free_shipping_threshold_paisa", nullable = false)
    @Builder.Default
    private Long freeShippingThresholdPaisa = 50000L;

    @Column(name = "standard_shipping_fee_paisa", nullable = false)
    @Builder.Default
    private Long standardShippingFeePaisa = 4900L;

    @Column(name = "default_return_window_days", nullable = false)
    @Builder.Default
    private Integer defaultReturnWindowDays = 7;

    @Column(name = "maintenance_mode", nullable = false)
    @Builder.Default
    private Boolean maintenanceMode = false;

    @Column(name = "maintenance_message", columnDefinition = "TEXT")
    private String maintenanceMessage;

    @Column(name = "updated_by")
    private UUID updatedBy;
}
