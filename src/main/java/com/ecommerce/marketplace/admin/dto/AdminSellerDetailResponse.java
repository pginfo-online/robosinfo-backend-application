package com.ecommerce.marketplace.admin.dto;

import com.ecommerce.marketplace.seller.dto.BankAccountResponse;
import com.ecommerce.marketplace.seller.dto.DocumentResponse;
import com.ecommerce.marketplace.seller.dto.SellerProfileResponse;
import lombok.*;

import java.util.List;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AdminSellerDetailResponse {
    private SellerProfileResponse seller;
    private List<DocumentResponse> documents;
    private List<BankAccountResponse> bankAccounts;
    private Long productCount;
}
