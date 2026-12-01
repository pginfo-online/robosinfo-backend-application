package com.ecommerce.marketplace.seller.dto;

import com.ecommerce.marketplace.identity.dto.UserProfileResponse;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Seller panel session: tokens (login/refresh only), the user, the seller profile (null if none yet) and gating state. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class SellerSessionResponse {
    private String accessToken;
    private String refreshToken;
    private Long expiresInMs;
    private UserProfileResponse user;
    private SellerProfileResponse seller;
    private SellerAccessState access;
}
