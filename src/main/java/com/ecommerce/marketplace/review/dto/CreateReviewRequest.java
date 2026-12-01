package com.ecommerce.marketplace.review.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.*;

import java.util.List;
import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreateReviewRequest {

    @NotNull(message = "Order ID is required")
    private UUID orderId;

    @NotNull(message = "Order item ID is required")
    private UUID orderItemId;

    @NotNull(message = "Rating is required")
    @Min(value = 1, message = "Rating must be at least 1")
    @Max(value = 5, message = "Rating cannot exceed 5")
    private Integer rating;

    @jakarta.validation.constraints.Size(max = 100, message = "Title must be at most 100 characters")
    private String title;
    @jakarta.validation.constraints.Size(max = 2000, message = "Review must be at most 2000 characters")
    private String comment;
    @jakarta.validation.constraints.Size(max = 5, message = "At most 5 photos")
    private List<@jakarta.validation.constraints.Pattern(regexp = "^(https?://\\S{1,490}|/uploads/\\S{1,490})$", message = "Invalid photo URL") String> photoUrls;
}
