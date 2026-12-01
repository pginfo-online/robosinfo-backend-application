package com.ecommerce.marketplace.catalog.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import jakarta.validation.constraints.Min;
import lombok.Data;

@Data
public class UpdateVariantRequest {
    /** JSON object string, e.g. {"color":"Black"} */
    @Size(max = 2000, message = "Variant attributes are too long")
    private String variantAttributes;
    @Min(0)
    @Max(value = 1000000, message = "Weight must be at most 1,000,000 grams")
    private Integer weightGrams;
    @Size(max = 100, message = "Dimensions must be at most 100 characters")
    private String dimensionsCm;
    private Boolean isActive;
}
