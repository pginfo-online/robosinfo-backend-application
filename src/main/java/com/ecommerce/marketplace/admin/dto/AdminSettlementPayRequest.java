package com.ecommerce.marketplace.admin.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.*;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AdminSettlementPayRequest {
    @NotBlank(message = "Payout reference is required")
    private String payoutReference;
}
