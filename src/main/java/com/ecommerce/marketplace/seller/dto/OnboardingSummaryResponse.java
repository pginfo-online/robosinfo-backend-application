package com.ecommerce.marketplace.seller.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/** Everything the onboarding wizard needs to resume where the seller left off. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OnboardingSummaryResponse {
    private SellerProfileResponse seller;
    private SellerAccessState access;
    private List<DocumentResponse> documents;
    private List<BankAccountResponse> bankAccounts;
    private Checklist checklist;
    private boolean canSubmit;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Checklist {
        private boolean businessDetails;
        private boolean documents;
        private boolean bankAccount;
    }
}
