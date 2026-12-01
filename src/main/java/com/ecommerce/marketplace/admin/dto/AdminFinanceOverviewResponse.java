package com.ecommerce.marketplace.admin.dto;

import lombok.*;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AdminFinanceOverviewResponse {
    private Long gmvPaisa;
    private Long capturedPaymentsPaisa;
    private Long totalRefundsPaisa;
    private Long pendingSettlementsPaisa;
    private Long approvedSettlementsPaisa;
    private Long paidSettlementsPaisa;
    private Long totalLedgerAccounts;
    private Long totalLedgerEntries;
}
