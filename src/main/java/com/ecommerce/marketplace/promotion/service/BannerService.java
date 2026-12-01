package com.ecommerce.marketplace.promotion.service;

import com.ecommerce.marketplace.audit.service.AuditLogService;
import com.ecommerce.marketplace.common.exception.BusinessRuleException;
import com.ecommerce.marketplace.common.exception.ResourceNotFoundException;
import com.ecommerce.marketplace.promotion.dto.BannerRequest;
import com.ecommerce.marketplace.promotion.dto.BannerResponse;
import com.ecommerce.marketplace.promotion.model.Banner;
import com.ecommerce.marketplace.promotion.repository.BannerRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class BannerService {

    private final BannerRepository bannerRepository;
    private final AuditLogService auditLogService;

    @Transactional(readOnly = true)
    public List<BannerResponse> getActiveBanners() {
        Instant now = Instant.now();
        return bannerRepository.findByIsActiveTrueOrderByDisplayOrderAsc().stream()
            .filter(b -> (b.getStartDate() == null || !now.isBefore(b.getStartDate()))
                && (b.getEndDate() == null || !now.isAfter(b.getEndDate())))
            .map(this::toResponse)
            .toList();
    }

    @Transactional(readOnly = true)
    public List<BannerResponse> getAllBanners() {
        return bannerRepository.findAllByOrderByDisplayOrderAscCreatedAtDesc().stream()
            .map(this::toResponse)
            .toList();
    }

    @Transactional
    public BannerResponse createBanner(UUID adminId, BannerRequest request) {
        validateDateRange(request.getStartDate(), request.getEndDate());
        Banner banner = Banner.builder()
            .title(request.getTitle().trim())
            .subtitle(request.getSubtitle())
            .imageUrl(request.getImageUrl().trim())
            .targetUrl(request.getTargetUrl())
            .placement(request.getPlacement() != null && !request.getPlacement().isBlank() ? request.getPlacement().trim() : "HOMEPAGE_HERO")
            .categoryId(request.getCategoryId())
            .displayOrder(request.getDisplayOrder() != null ? request.getDisplayOrder() : 0)
            .startDate(request.getStartDate())
            .endDate(request.getEndDate())
            .isActive(request.getIsActive() != null ? request.getIsActive() : true)
            .createdBy(adminId)
            .build();
        banner = bannerRepository.save(banner);
        auditLogService.record(adminId, "ROLE_ADMIN", "CREATE_BANNER", "BANNER", banner.getId(), null, Map.of("title", banner.getTitle(), "placement", banner.getPlacement()), null);
        return toResponse(banner);
    }

    @Transactional
    public BannerResponse updateBanner(UUID adminId, UUID id, BannerRequest request) {
        validateDateRange(request.getStartDate(), request.getEndDate());
        Banner banner = bannerRepository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException("Banner", id.toString()));
        banner.setTitle(request.getTitle().trim());
        banner.setSubtitle(request.getSubtitle());
        banner.setImageUrl(request.getImageUrl().trim());
        banner.setTargetUrl(request.getTargetUrl());
        if (request.getPlacement() != null && !request.getPlacement().isBlank()) {
            banner.setPlacement(request.getPlacement().trim());
        }
        banner.setCategoryId(request.getCategoryId());
        if (request.getDisplayOrder() != null) {
            banner.setDisplayOrder(request.getDisplayOrder());
        }
        banner.setStartDate(request.getStartDate());
        banner.setEndDate(request.getEndDate());
        if (request.getIsActive() != null) {
            banner.setIsActive(request.getIsActive());
        }
        banner = bannerRepository.save(banner);
        auditLogService.record(adminId, "ROLE_ADMIN", "UPDATE_BANNER", "BANNER", banner.getId(), null, Map.of("title", banner.getTitle(), "isActive", banner.getIsActive()), null);
        return toResponse(banner);
    }

    @Transactional
    public BannerResponse toggleBannerStatus(UUID adminId, UUID id, boolean active) {
        Banner banner = bannerRepository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException("Banner", id.toString()));
        banner.setIsActive(active);
        banner = bannerRepository.save(banner);
        auditLogService.record(adminId, "ROLE_ADMIN", "TOGGLE_BANNER", "BANNER", banner.getId(), null, Map.of("isActive", active), null);
        return toResponse(banner);
    }

    @Transactional
    public void deleteBanner(UUID adminId, UUID id) {
        Banner banner = bannerRepository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException("Banner", id.toString()));
        bannerRepository.delete(banner);
        auditLogService.record(adminId, "ROLE_ADMIN", "DELETE_BANNER", "BANNER", id, Map.of("title", banner.getTitle()), null, "Deleted banner");
    }

    private void validateDateRange(Instant startDate, Instant endDate) {
        if (startDate != null && endDate != null && endDate.isBefore(startDate)) {
            throw new BusinessRuleException("Banner end date must be after start date", "INVALID_DATE_RANGE");
        }
    }

    private BannerResponse toResponse(Banner b) {
        return BannerResponse.builder()
            .id(b.getId())
            .title(b.getTitle())
            .subtitle(b.getSubtitle())
            .imageUrl(b.getImageUrl())
            .targetUrl(b.getTargetUrl())
            .placement(b.getPlacement())
            .categoryId(b.getCategoryId())
            .displayOrder(b.getDisplayOrder())
            .startDate(b.getStartDate())
            .endDate(b.getEndDate())
            .isActive(b.getIsActive())
            .createdAt(b.getCreatedAt())
            .updatedAt(b.getUpdatedAt())
            .build();
    }
}
