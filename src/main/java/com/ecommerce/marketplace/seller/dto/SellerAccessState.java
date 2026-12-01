package com.ecommerce.marketplace.seller.dto;

import com.ecommerce.marketplace.seller.model.OnboardingStatus;
import com.ecommerce.marketplace.seller.model.Seller;
import com.ecommerce.marketplace.seller.model.SellerStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * What the seller panel should show. Computed only on the server so clients never re-derive gating rules.
 * nextStep: REGISTER_BUSINESS | COMPLETE_ONBOARDING | AWAITING_REVIEW | RESUBMIT | SUSPENDED | NONE
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SellerAccessState {
    private SellerStatus status;
    private OnboardingStatus onboardingStatus;
    /** True only for VERIFIED sellers: may list products, change stock, fulfil orders. */
    private boolean canOperate;
    /** True while business details, documents and bank accounts may be edited (REGISTERED or REJECTED). */
    private boolean onboardingEditable;
    private String nextStep;
    private String rejectionReason;

    public static boolean isEditable(SellerStatus status) {
        return status == SellerStatus.REGISTERED || status == SellerStatus.REJECTED;
    }

    public static SellerAccessState of(Seller seller) {
        if (seller == null) {
            return SellerAccessState.builder().canOperate(false).onboardingEditable(false)
                .nextStep("REGISTER_BUSINESS").build();
        }
        String next = switch (seller.getStatus()) {
            case VERIFIED -> "NONE";
            case UNDER_REVIEW -> "AWAITING_REVIEW";
            case REJECTED -> "RESUBMIT";
            case SUSPENDED -> "SUSPENDED";
            case REGISTERED -> "COMPLETE_ONBOARDING";
        };
        return SellerAccessState.builder()
            .status(seller.getStatus())
            .onboardingStatus(seller.getOnboardingStatus())
            .canOperate(seller.getStatus() == SellerStatus.VERIFIED)
            .onboardingEditable(isEditable(seller.getStatus()))
            .nextStep(next)
            .rejectionReason(seller.getStatus() == SellerStatus.REJECTED ? seller.getRejectionReason() : null)
            .build();
    }
}
