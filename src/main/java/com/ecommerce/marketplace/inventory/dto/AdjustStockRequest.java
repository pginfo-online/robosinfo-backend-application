package com.ecommerce.marketplace.inventory.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import com.ecommerce.marketplace.inventory.model.InventoryEventType;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AdjustStockRequest {

    @NotNull(message = "Variant ID is required")
    private UUID variantId;

    private UUID warehouseId;

    @NotNull(message = "Quantity change is required")
    @Min(value = -100000, message = "Quantity change must be between -100000 and 100000")
    @Max(value = 100000, message = "Quantity change must be between -100000 and 100000")
    private Integer qtyChange;

    @Builder.Default
    private InventoryEventType eventType = InventoryEventType.ADJUSTMENT;

    @Size(max = 200, message = "Reason must be at most 200 characters")
    private String reason;
}
