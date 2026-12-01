package com.ecommerce.marketplace.catalog.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.UUID;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class ProductRequest {

    @NotBlank(message = "Product title is required")
    @Size(max = 255, message = "Product title must be at most 255 characters")
    private String title;

    @Size(max = 255, message = "Slug must be at most 255 characters")
    private String slug;

    @Size(max = 10000, message = "Description must be at most 10,000 characters")
    private String description;

    @NotNull(message = "Category ID is required")
    private UUID categoryId;

    private UUID brandId;

    @Size(max = 10000, message = "Attributes are too long")
    private String attributes;

    @Valid
    private List<VariantRequest> variants;
}
