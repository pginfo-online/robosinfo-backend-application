package com.ecommerce.marketplace.support.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import com.ecommerce.marketplace.support.model.TicketCategory;
import com.ecommerce.marketplace.support.model.TicketPriority;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.*;

import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreateTicketRequest {

    private UUID orderId;
    private UUID orderItemId;

    @NotNull(message = "Category is required")
    private TicketCategory category;

    @Builder.Default
    private TicketPriority priority = TicketPriority.MEDIUM;

    @NotBlank(message = "Subject is required")
    @Size(min = 3, max = 200, message = "Subject must be 3-200 characters")
    private String subject;

    @NotBlank(message = "Description is required")
    @Size(min = 5, max = 4000, message = "Description must be 5-4000 characters")
    private String description;
}
