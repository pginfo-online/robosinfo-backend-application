package com.ecommerce.marketplace.promotion.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BannerRequest {
    @NotBlank(message = "Banner title is required")
    private String title;
    private String subtitle;
    @NotBlank(message = "Banner image URL is required")
    private String imageUrl;
    private String targetUrl;
    private String placement;
    private UUID categoryId;
    private Integer displayOrder;
    private Instant startDate;
    private Instant endDate;
    private Boolean isActive;
}
