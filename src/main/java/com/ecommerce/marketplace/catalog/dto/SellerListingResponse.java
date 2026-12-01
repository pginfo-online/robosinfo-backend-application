package com.ecommerce.marketplace.catalog.dto;

import com.ecommerce.marketplace.catalog.model.ConditionType;
import com.ecommerce.marketplace.catalog.model.FulfillmentType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SellerListingResponse {

    private UUID id;
    private UUID sellerId;
    private UUID variantId;
    private Long mrpPaisa;
    private Long sellingPricePaisa;
    private Boolean isActive;
    private ConditionType condition;
    private FulfillmentType fulfillmentType;
    /** Public storefront fields: the selling business and live stock (available = physical - reserved - damaged). */
    private String sellerName;
    private Integer availableQty;
    private Boolean inStock;
}
