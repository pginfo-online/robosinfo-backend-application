package com.ecommerce.marketplace.identity.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AddressRequest {

    @jakarta.validation.constraints.Size(max = 50, message = "Label must be at most 50 characters")
    private String label;

    @NotBlank(message = "Address line 1 is required")
    @jakarta.validation.constraints.Size(max = 200, message = "Address line 1 must be at most 200 characters")
    private String line1;

    @jakarta.validation.constraints.Size(max = 200, message = "Address line 2 must be at most 200 characters")
    private String line2;

    @NotBlank(message = "City is required")
    @jakarta.validation.constraints.Size(max = 100, message = "City must be at most 100 characters")
    private String city;

    @NotBlank(message = "State is required")
    @jakarta.validation.constraints.Size(max = 100, message = "State must be at most 100 characters")
    private String state;

    @NotBlank(message = "Pincode is required")
    @Pattern(regexp = "^\\d{6}$", message = "Pincode must be 6 digits")
    private String pincode;

    @Builder.Default
    private String country = "IN";

    private BigDecimal lat;
    private BigDecimal lng;

    private Boolean isDefault;
}
