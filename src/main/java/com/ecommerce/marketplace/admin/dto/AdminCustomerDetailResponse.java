package com.ecommerce.marketplace.admin.dto;

import com.ecommerce.marketplace.identity.model.UserAddress;
import com.ecommerce.marketplace.order.dto.OrderResponse;
import lombok.*;

import java.util.List;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AdminCustomerDetailResponse {
    private CustomerAccountResponse customer;
    private List<UserAddress> addresses;
    private List<OrderResponse> recentOrders;
}
