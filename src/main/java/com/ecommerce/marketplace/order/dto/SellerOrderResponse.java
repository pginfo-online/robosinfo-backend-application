package com.ecommerce.marketplace.order.dto;

import com.ecommerce.marketplace.order.model.OrderItemStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SellerOrderResponse {

    private UUID orderId;
    private UUID orderItemId;
    private String orderNumber;
    private UUID customerId;
    private String customerName;
    private String customerPhone;
    private String shippingAddress;
    private String city;
    private String state;
    private String pincode;

    private UUID variantId;
    private String productTitle;
    private String sku;
    private String imageUrl;
    private Integer qty;
    private Long unitPricePaisa;
    private Long totalPaisa;
    private Long taxPaisa;

    private OrderItemStatus status;
    private String orderStatus;
    private String carrierName;
    private String trackingNumber;
    private String trackingUrl;
    private java.time.Instant packedAt;
    private java.time.Instant shippedAt;
    private java.time.Instant cancelledAt;
    private String cancelReason;
    /** Actions the seller may take now: PACK, SHIP, CANCEL. Computed server-side from the state machine. */
    private java.util.List<String> allowedActions;

    /** On a warehouse pick list: the seller can no longer cancel it. */
    private boolean inWarehouseFulfilment;

    /** Picked, packed and shipped by a marketplace warehouse, not by the seller. */
    private boolean fulfilledByWarehouse;

    private Instant createdAt;
}
