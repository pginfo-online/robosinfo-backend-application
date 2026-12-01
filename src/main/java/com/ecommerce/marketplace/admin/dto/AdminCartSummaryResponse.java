package com.ecommerce.marketplace.admin.dto;

import com.ecommerce.marketplace.cart.model.CartStatus;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AdminCartSummaryResponse {
    private UUID id;
    private UUID customerId;
    private String customerName;
    private CartStatus status;
    private int itemCount;
    private Instant updatedAt;
}
