package com.ecommerce.marketplace.admin.dto;

import com.ecommerce.marketplace.delivery.dto.ShipmentResponse;
import com.ecommerce.marketplace.order.dto.OrderResponse;
import lombok.*;

import java.util.List;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AdminOrderDetailResponse {
    private OrderResponse order;
    private String customerName;
    private String customerEmail;
    private String customerPhone;
    private List<AdminPaymentResponse> payments;
    private List<AdminRefundResponse> refunds;
    private List<ShipmentResponse> shipments;
}
