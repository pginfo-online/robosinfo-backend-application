package com.ecommerce.marketplace.finance.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TransactionItemResponse {

    private UUID id;
    private String orderNumber;
    private String productTitle;
    private Long grossAmountPaisa;
    /** Seller commission rate applied, in basis points (1000 = 10%). */
    private Integer commissionRateBps;
    /** Estimates until a settlement is generated; settlements are authoritative. */
    private Boolean estimated;
    private Long commissionPaisa;
    private Long fixedFeePaisa;
    private Long gstOnFeePaisa;
    private Long tdsPaisa;
    private Long netCreditPaisa;
    private String status;
    private Instant createdAt;
}
