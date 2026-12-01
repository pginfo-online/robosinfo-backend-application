package com.ecommerce.marketplace.order.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ShipOrderRequest {

    @NotBlank(message = "Carrier name is required")
    @Size(max = 100, message = "Courier name must be at most 100 characters")
    private String carrierName;

    @NotBlank(message = "Tracking number is required")
    @Size(max = 100, message = "Tracking number must be at most 100 characters")
    @Pattern(regexp = "^[A-Za-z0-9][A-Za-z0-9 ./_-]*$", message = "Tracking number can contain letters, numbers, space, dot, slash, dash and underscore")
    private String trackingNumber;

    @Size(max = 500, message = "Tracking link must be at most 500 characters")
    @Pattern(regexp = "^$|^https?://\\S+$", message = "Tracking link must start with http:// or https://")
    private String trackingUrl;

    @Size(max = 500, message = "Notes must be at most 500 characters")
    private String notes;
}
