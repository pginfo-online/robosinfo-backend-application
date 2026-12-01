package com.ecommerce.marketplace.returns.dto;

import com.ecommerce.marketplace.returns.model.ReturnReason;
import com.ecommerce.marketplace.returns.model.ReturnType;
import jakarta.validation.constraints.NotNull;
import lombok.*;

import java.util.List;
import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreateReturnRequest {

    @NotNull(message = "Order ID is required")
    private UUID orderId;

    @NotNull(message = "Order Item ID is required")
    private UUID orderItemId;

    @Builder.Default
    private ReturnType returnType = ReturnType.REFUND;

    @NotNull(message = "Return reason is required")
    private ReturnReason reason;

    @jakarta.validation.constraints.Size(max = 500, message = "Notes must be at most 500 characters")
    private String customerNotes;
    @jakarta.validation.constraints.Size(max = 5, message = "At most 5 photos")
    private List<@jakarta.validation.constraints.Pattern(regexp = "^(https?://\\S{1,490}|/uploads/\\S{1,490})$", message = "Invalid photo URL") String> photoUrls;
}
