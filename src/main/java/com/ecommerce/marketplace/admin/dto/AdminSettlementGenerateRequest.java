package com.ecommerce.marketplace.admin.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.*;

import java.time.LocalDate;
import java.util.UUID;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AdminSettlementGenerateRequest {
    @NotNull(message = "Seller ID is required")
    private UUID sellerId;

    @NotNull(message = "Period start is required")
    private LocalDate periodStart;

    @NotNull(message = "Period end is required")
    private LocalDate periodEnd;

    @Min(0)
    private Long grossPaisa;

    @Min(0)
    private Long commissionPaisa;

    @Min(0)
    private Long taxPaisa;
}
