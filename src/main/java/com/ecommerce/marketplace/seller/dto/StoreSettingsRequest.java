package com.ecommerce.marketplace.seller.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class StoreSettingsRequest {

    @Size(max = 200, message = "Business name must be at most 200 characters")
    private String businessName;
    @Email(message = "Enter a valid support email")
    @Size(max = 150, message = "Support email must be at most 150 characters")
    private String supportEmail;
    @Pattern(regexp = "^$|^[6-9]\\d{9}$", message = "Support phone must be a valid 10-digit Indian mobile number")
    private String supportPhone;
    @Size(max = 1000, message = "Store description must be at most 1000 characters")
    private String storeDescription;
    @Size(max = 500, message = "Pickup address must be at most 500 characters")
    private String pickupAddress;
    @Min(value = 0, message = "Return window cannot be negative")
    @Max(value = 99, message = "Return window must be at most 99 days")
    private Integer returnPolicyDays;
}
