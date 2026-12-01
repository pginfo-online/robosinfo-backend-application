package com.ecommerce.marketplace.admin.dto;

import com.ecommerce.marketplace.payment.model.WebhookStatus;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AdminWebhookResponse {
    private UUID id;
    private String provider;
    private String eventId;
    private String eventType;
    private WebhookStatus status;
    private String errorMessage;
    private Instant processedAt;
    private Instant receivedAt;
}
