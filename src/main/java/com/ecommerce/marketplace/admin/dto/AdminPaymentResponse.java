package com.ecommerce.marketplace.admin.dto;

import com.ecommerce.marketplace.payment.model.PaymentMethod;
import com.ecommerce.marketplace.payment.model.PaymentStatus;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AdminPaymentResponse {
    private UUID id;
    private UUID orderId;
    private Long amountPaisa;
    private String currency;
    private PaymentMethod method;
    private PaymentStatus status;
    private String razorpayOrderId;
    private String razorpayPaymentId;
    private String failureReason;
    private Instant authorizedAt;
    private Instant capturedAt;
    private Instant createdAt;
}
