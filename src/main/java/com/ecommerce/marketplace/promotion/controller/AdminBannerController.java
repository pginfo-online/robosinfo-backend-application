package com.ecommerce.marketplace.promotion.controller;

import com.ecommerce.marketplace.common.dto.ApiResponse;
import com.ecommerce.marketplace.identity.security.UserPrincipal;
import com.ecommerce.marketplace.promotion.dto.BannerRequest;
import com.ecommerce.marketplace.promotion.dto.BannerResponse;
import com.ecommerce.marketplace.promotion.service.BannerService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin/banners")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
@Tag(name = "Admin Promotional Banners", description = "Endpoints for creating and managing marketplace promotional banners")
public class AdminBannerController {

    private final BannerService bannerService;

    @GetMapping
    @Operation(summary = "List all promotional banners")
    public ResponseEntity<ApiResponse<List<BannerResponse>>> getAllBanners() {
        return ResponseEntity.ok(ApiResponse.success(bannerService.getAllBanners()));
    }

    @PostMapping
    @Operation(summary = "Create a new promotional banner")
    public ResponseEntity<ApiResponse<BannerResponse>> createBanner(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody BannerRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Banner created", bannerService.createBanner(principal.getId(), request)));
    }

    @PutMapping("/{id}")
    @Operation(summary = "Update a promotional banner")
    public ResponseEntity<ApiResponse<BannerResponse>> updateBanner(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable UUID id,
            @Valid @RequestBody BannerRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Banner updated", bannerService.updateBanner(principal.getId(), id, request)));
    }

    @PatchMapping("/{id}/status")
    @Operation(summary = "Activate or deactivate a promotional banner")
    public ResponseEntity<ApiResponse<BannerResponse>> toggleStatus(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable UUID id,
            @RequestParam boolean active) {
        return ResponseEntity.ok(ApiResponse.success("Banner status updated", bannerService.toggleBannerStatus(principal.getId(), id, active)));
    }

    @DeleteMapping("/{id}")
    @Operation(summary = "Delete a promotional banner")
    public ResponseEntity<ApiResponse<Void>> deleteBanner(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable UUID id) {
        bannerService.deleteBanner(principal.getId(), id);
        return ResponseEntity.ok(ApiResponse.success("Banner deleted", null));
    }
}
