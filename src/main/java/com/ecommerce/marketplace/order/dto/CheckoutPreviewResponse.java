package com.ecommerce.marketplace.order.dto;

import com.ecommerce.marketplace.cart.dto.CartItemResponse;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/** Checkout summary calculated by the server from the customer's own cart. */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CheckoutPreviewResponse {
    private List<CartItemResponse> items;
    private Integer itemCount;
    private Long subtotalPaisa;
    private Long discountPaisa;
    private Long taxPaisa;
    private Long shippingPaisa;
    private Long totalPaisa;
    /** Applied coupon code, or null when none / invalid. */
    private String couponCode;
    /** Why the coupon was not applied, when one was given. */
    private String couponMessage;
    /** False when an item is out of stock or above available quantity. */
    private boolean purchasable;
}
