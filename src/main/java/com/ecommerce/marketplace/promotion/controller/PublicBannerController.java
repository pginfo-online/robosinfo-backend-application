package com.ecommerce.marketplace.promotion.controller;

import com.ecommerce.marketplace.common.dto.ApiResponse;
import com.ecommerce.marketplace.promotion.dto.BannerResponse;
import com.ecommerce.marketplace.promotion.service.BannerService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/promotions/banners")
@RequiredArgsConstructor
@Tag(name = "Promotions & Banners", description = "Public promotional banners for storefront")
public class PublicBannerController {

    private final BannerService bannerService;

    @GetMapping
    @Operation(summary = "List currently active promotional banners")
    public ResponseEntity<ApiResponse<List<BannerResponse>>> getActiveBanners() {
        return ResponseEntity.ok(ApiResponse.success(bannerService.getActiveBanners()));
    }
}
