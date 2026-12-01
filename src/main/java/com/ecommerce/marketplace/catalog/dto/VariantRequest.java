package com.ecommerce.marketplace.catalog.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class VariantRequest {

    @NotBlank(message = "SKU is required")
    @Size(max = 100, message = "SKU must be at most 100 characters")
    private String sku;

    @NotBlank(message = "Variant attributes JSON is required")
    @Size(max = 2000, message = "Variant attributes are too long")
    private String variantAttributes;

    @Min(value = 0, message = "Weight cannot be negative")
    @Max(value = 1000000, message = "Weight must be at most 1,000,000 grams")
    private Integer weightGrams;
    @Size(max = 100, message = "Dimensions must be at most 100 characters")
    private String dimensionsCm;
}
