package com.ecommerce.marketplace.promotion.dto;

import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BannerResponse {
    private UUID id;
    private String title;
    private String subtitle;
    private String imageUrl;
    private String targetUrl;
    private String placement;
    private UUID categoryId;
    private Integer displayOrder;
    private Instant startDate;
    private Instant endDate;
    private Boolean isActive;
    private Instant createdAt;
    private Instant updatedAt;
}
