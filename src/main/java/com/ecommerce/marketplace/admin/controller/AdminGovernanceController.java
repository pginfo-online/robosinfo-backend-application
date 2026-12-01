package com.ecommerce.marketplace.admin.controller;

import com.ecommerce.marketplace.admin.dto.*;
import com.ecommerce.marketplace.admin.service.AdminGovernanceService;
import com.ecommerce.marketplace.common.dto.ApiResponse;
import com.ecommerce.marketplace.common.dto.PageResponse;
import com.ecommerce.marketplace.identity.model.UserStatus;
import com.ecommerce.marketplace.identity.security.UserPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
@Tag(name = "Admin Governance & Settings", description = "Admin user management, immutable audit logs, platform settings, system health, and CSV exports")
public class AdminGovernanceController {

    private final AdminGovernanceService governanceService;

    // ── Admin & Staff Users ──────────────────────────────────────
    @GetMapping("/users")
    @Operation(summary = "List administrative and staff accounts")
    public ResponseEntity<ApiResponse<PageResponse<AdminUserSummaryResponse>>> getAdminUsers(
            @PageableDefault(size = 20) Pageable pageable) {
        return ResponseEntity.ok(ApiResponse.success(governanceService.getAdminUsers(pageable)));
    }

    @PostMapping("/users")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @Operation(summary = "Create a new admin or warehouse staff account (Super Admin only)")
    public ResponseEntity<ApiResponse<AdminUserSummaryResponse>> createAdminUser(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody CreateAdminUserRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Admin user created",
            governanceService.createAdminUser(principal.getId(), request)));
    }

    @PatchMapping("/users/{id}/status")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @Operation(summary = "Update admin/staff account status (Super Admin only)")
    public ResponseEntity<ApiResponse<AdminUserSummaryResponse>> updateAdminUserStatus(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable UUID id,
            @RequestBody Map<String, String> body) {
        UserStatus status = UserStatus.valueOf(body.getOrDefault("status", "SUSPENDED").toUpperCase());
        return ResponseEntity.ok(ApiResponse.success("User status updated",
            governanceService.updateUserStatus(principal.getId(), id, status)));
    }

    @PatchMapping("/users/{id}/roles")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @Operation(summary = "Update user roles (Super Admin only, prevents self-demotion)")
    public ResponseEntity<ApiResponse<AdminUserSummaryResponse>> updateUserRoles(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable UUID id,
            @Valid @RequestBody UpdateUserRolesRequest request) {
        return ResponseEntity.ok(ApiResponse.success("User roles updated",
            governanceService.updateUserRoles(principal.getId(), id, request.getRoles())));
    }

    // ── Immutable Audit Logs ─────────────────────────────────────
    @GetMapping("/audit-logs")
    @Operation(summary = "Search immutable admin audit logs")
    public ResponseEntity<ApiResponse<PageResponse<AdminAuditLogResponse>>> getAuditLogs(
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String targetType,
            @RequestParam(required = false) UUID actorId,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @PageableDefault(size = 25) Pageable pageable) {
        return ResponseEntity.ok(ApiResponse.success(
            governanceService.searchAuditLogs(action, targetType, actorId, from, to, pageable)));
    }

    // ── Platform Settings & Runtime Info ─────────────────────────
    @GetMapping("/settings")
    @Operation(summary = "Get persisted marketplace platform settings")
    public ResponseEntity<ApiResponse<PlatformSettingsResponse>> getSettings() {
        return ResponseEntity.ok(ApiResponse.success(governanceService.getSettings()));
    }

    @PutMapping("/settings")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @Operation(summary = "Update persisted marketplace platform settings (Super Admin only)")
    public ResponseEntity<ApiResponse<PlatformSettingsResponse>> updateSettings(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody PlatformSettingsRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Platform settings updated",
            governanceService.updateSettings(principal.getId(), request)));
    }

    @GetMapping("/settings/system-info")
    @Operation(summary = "Get non-secret runtime health and infrastructure status")
    public ResponseEntity<ApiResponse<SystemInfoResponse>> getSystemInfo() {
        return ResponseEntity.ok(ApiResponse.success(governanceService.getSystemInfo()));
    }

    // ── CSV Reports & Data Exports ───────────────────────────────
    @GetMapping(value = "/exports/{resource}", produces = "text/csv")
    @Operation(summary = "Export resource dataset as formula-safe CSV")
    public ResponseEntity<byte[]> exportCsv(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable String resource) {
        String csv = governanceService.exportResourceCsv(principal.getId(), resource);
        String safeFile = resource.replaceAll("[^a-zA-Z0-9_-]", "") + "-export.csv";
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + safeFile + "\"")
            .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
            .body(csv.getBytes(StandardCharsets.UTF_8));
    }
}
