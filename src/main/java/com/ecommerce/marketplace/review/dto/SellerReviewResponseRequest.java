package com.ecommerce.marketplace.review.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import jakarta.validation.constraints.NotBlank;
import lombok.*;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SellerReviewResponseRequest {

    @NotBlank(message = "Response message cannot be blank")
    @Size(min = 2, max = 1000, message = "Response must be 2-1000 characters")
    private String response;
}
