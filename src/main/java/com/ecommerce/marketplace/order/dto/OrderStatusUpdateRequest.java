package com.ecommerce.marketplace.order.dto;

import com.ecommerce.marketplace.order.model.OrderStatus;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class OrderStatusUpdateRequest {

    @NotNull(message = "Status is required")
    private OrderStatus status;

    /** Required for admin overrides; stored in the status history. */
    @jakarta.validation.constraints.Size(max = 500, message = "Reason must be at most 500 characters")
    private String reason;
}
