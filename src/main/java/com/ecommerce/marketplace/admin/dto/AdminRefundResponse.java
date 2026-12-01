package com.ecommerce.marketplace.admin.dto;

import com.ecommerce.marketplace.payment.model.RefundStatus;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AdminRefundResponse {
    private UUID id;
    private UUID paymentIntentId;
    private UUID orderId;
    private UUID orderItemId;
    private Long amountPaisa;
    private String reason;
    private RefundStatus status;
    private String razorpayRefundId;
    private UUID initiatedBy;
    private Instant initiatedAt;
    private Instant completedAt;
}
