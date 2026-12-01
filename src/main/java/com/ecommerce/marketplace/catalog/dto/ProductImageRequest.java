package com.ecommerce.marketplace.catalog.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.UUID;

@Data
public class ProductImageRequest {
    @NotBlank(message = "Image URL is required")
    @Size(max = 500)
    @Pattern(regexp = "^(https?://|/uploads/).+", message = "Image URL must come from the upload endpoint")
    private String url;
    private UUID variantId;
    private Boolean isPrimary;
    @Size(max = 255)
    private String altText;
}
