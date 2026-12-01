package com.ecommerce.marketplace.admin.dto;

import com.ecommerce.marketplace.finance.model.AccountType;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AdminLedgerAccountResponse {
    private UUID id;
    private String name;
    private AccountType accountType;
    private String ownerType;
    private UUID ownerId;
    private Long balancePaisa;
    private String currency;
    private Boolean isSystem;
    private Instant createdAt;
}
