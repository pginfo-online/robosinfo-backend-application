package com.ecommerce.marketplace.admin.controller;

import com.ecommerce.marketplace.admin.dto.*;
import com.ecommerce.marketplace.admin.service.AdminService;
import com.ecommerce.marketplace.catalog.dto.ProductResponse;
import com.ecommerce.marketplace.catalog.model.ProductStatus;
import com.ecommerce.marketplace.catalog.service.ProductService;
import com.ecommerce.marketplace.common.dto.ApiResponse;
import com.ecommerce.marketplace.common.dto.PageResponse;
import com.ecommerce.marketplace.identity.model.UserStatus;
import com.ecommerce.marketplace.identity.security.UserPrincipal;
import com.ecommerce.marketplace.order.dto.OrderResponse;
import com.ecommerce.marketplace.order.model.OrderStatus;
import com.ecommerce.marketplace.seller.dto.SellerProfileResponse;
import com.ecommerce.marketplace.seller.model.SellerStatus;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
@Tag(name = "Admin Operations & Governance", description = "Endpoints for platform administration, seller approval, product moderation, and business health metrics")
public class AdminController {

    private final AdminService adminService;
    private final ProductService productService;

    // ── Seller Approval / KYC ────────────────────────────────────
    @PostMapping("/sellers/{id}/approve")
    @Operation(summary = "Approve seller KYC application and activate seller account")
    public ResponseEntity<ApiResponse<SellerProfileResponse>> approveSeller(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable UUID id) {
        SellerProfileResponse response = adminService.approveSeller(principal.getId(), id);
        return ResponseEntity.ok(ApiResponse.success("Seller approved successfully", response));
    }

    @PostMapping("/sellers/{id}/reject")
    @Operation(summary = "Reject seller KYC application with reason")
    public ResponseEntity<ApiResponse<SellerProfileResponse>> rejectSeller(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable UUID id,
            @Valid @RequestBody RejectReasonRequest request) {
        SellerProfileResponse response = adminService.rejectSeller(principal.getId(), id, request.getReason());
        return ResponseEntity.ok(ApiResponse.success("Seller rejected", response));
    }

    @PostMapping("/sellers/{id}/suspend")
    @Operation(summary = "Suspend an active seller account")
    public ResponseEntity<ApiResponse<SellerProfileResponse>> suspendSeller(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable UUID id,
            @RequestBody(required = false) RejectReasonRequest request) {
        String reason = request != null ? request.getReason() : "Suspended by administrator";
        return ResponseEntity.ok(ApiResponse.success("Seller suspended",
            adminService.updateSellerStatus(principal.getId(), id, SellerStatus.SUSPENDED, reason)));
    }

    @PostMapping("/sellers/{id}/reactivate")
    @Operation(summary = "Reactivate a suspended seller account")
    public ResponseEntity<ApiResponse<SellerProfileResponse>> reactivateSeller(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.success("Seller reactivated",
            adminService.updateSellerStatus(principal.getId(), id, SellerStatus.VERIFIED, "Reactivated by administrator")));
    }

    @PatchMapping("/sellers/{id}/commission")
    @Operation(summary = "Update seller commission rate in basis points")
    public ResponseEntity<ApiResponse<SellerProfileResponse>> updateSellerCommission(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable UUID id,
            @RequestBody Map<String, Integer> body) {
        Integer bps = body.get("commissionRateBps");
        return ResponseEntity.ok(ApiResponse.success("Seller commission updated",
            adminService.updateSellerCommission(principal.getId(), id, bps != null ? bps : 1000)));
    }

    @GetMapping("/sellers")
    @Operation(summary = "List sellers with optional status and search filter")
    public ResponseEntity<ApiResponse<PageResponse<SellerProfileResponse>>> getSellers(
            @RequestParam(required = false) SellerStatus status,
            @RequestParam(required = false) String search,
            @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable) {
        PageResponse<SellerProfileResponse> response = adminService.getSellers(status, search, pageable);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @GetMapping("/sellers/{id}")
    @Operation(summary = "Get full seller details including documents and bank accounts")
    public ResponseEntity<ApiResponse<AdminSellerDetailResponse>> getSellerDetail(@PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.success(adminService.getSellerDetail(id)));
    }

    @PostMapping("/sellers/{id}/documents/{docId}/verify")
    @Operation(summary = "Approve or reject a specific KYC document")
    public ResponseEntity<ApiResponse<Void>> verifyDocument(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable UUID id,
            @PathVariable UUID docId,
            @RequestParam boolean approved,
            @RequestParam(required = false) String reason) {
        adminService.verifySellerDocument(principal.getId(), docId, approved, reason);
        return ResponseEntity.ok(ApiResponse.success("Document verification updated", null));
    }

    // ── Product Moderation & Catalog Oversight ───────────────────
    @GetMapping("/products")
    @Operation(summary = "List all marketplace products across all statuses with filters")
    public ResponseEntity<ApiResponse<PageResponse<ProductResponse>>> getAllProducts(
            @RequestParam(required = false) ProductStatus status,
            @RequestParam(required = false) UUID categoryId,
            @RequestParam(required = false) UUID brandId,
            @RequestParam(required = false) String search,
            @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable) {
        return ResponseEntity.ok(ApiResponse.success(
            adminService.getAdminProducts(status, categoryId, brandId, search, pageable)));
    }

    @GetMapping("/products/{id}")
    @Operation(summary = "Get product details for admin moderation")
    public ResponseEntity<ApiResponse<ProductResponse>> getProductDetail(@PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.success(productService.getProductById(id)));
    }

    @PostMapping("/products/{id}/approve")
    @Operation(summary = "Approve product for marketplace catalog publishing")
    public ResponseEntity<ApiResponse<ProductResponse>> approveProduct(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable UUID id) {
        ProductResponse response = adminService.approveProduct(principal.getId(), id);
        return ResponseEntity.ok(ApiResponse.success("Product approved", response));
    }

    @PostMapping("/products/{id}/reject")
    @Operation(summary = "Reject product listing with reason")
    public ResponseEntity<ApiResponse<ProductResponse>> rejectProduct(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable UUID id,
            @Valid @RequestBody RejectReasonRequest request) {
        ProductResponse response = adminService.rejectProduct(principal.getId(), id, request.getReason());
        return ResponseEntity.ok(ApiResponse.success("Product rejected", response));
    }

    @PostMapping("/products/{id}/suspend")
    @Operation(summary = "Suspend a marketplace product")
    public ResponseEntity<ApiResponse<ProductResponse>> suspendProduct(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable UUID id,
            @RequestBody(required = false) RejectReasonRequest request) {
        String reason = request != null ? request.getReason() : "Suspended by administrator";
        return ResponseEntity.ok(ApiResponse.success("Product suspended",
            adminService.updateProductStatus(principal.getId(), id, ProductStatus.SUSPENDED, reason)));
    }

    @PostMapping("/products/{id}/reactivate")
    @Operation(summary = "Reactivate a suspended product")
    public ResponseEntity<ApiResponse<ProductResponse>> reactivateProduct(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.success("Product reactivated",
            adminService.updateProductStatus(principal.getId(), id, ProductStatus.APPROVED, null)));
    }

    @GetMapping("/products/pending")
    @Operation(summary = "List products pending moderation review")
    public ResponseEntity<ApiResponse<PageResponse<ProductResponse>>> getPendingProducts(
            @PageableDefault(size = 10) Pageable pageable) {
        PageResponse<ProductResponse> response = adminService.getPendingProducts(pageable);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    // ── Platform Health, Metrics & Analytics ─────────────────────
    @GetMapping("/metrics/overview")
    @Operation(summary = "Get platform overview metrics: GMV, order volume, active sellers, catalog counts, and disputes")
    public ResponseEntity<ApiResponse<AdminMetricsOverviewResponse>> getOverviewMetrics() {
        AdminMetricsOverviewResponse response = adminService.getPlatformMetrics();
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @GetMapping("/analytics")
    @Operation(summary = "Get detailed analytics breakdown and daily time-series over a date range")
    public ResponseEntity<ApiResponse<AdminAnalyticsResponse>> getAnalytics(
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to) {
        return ResponseEntity.ok(ApiResponse.success(adminService.getAnalytics(from, to)));
    }

    // ── Orders Oversight ─────────────────────────────────────────
    @GetMapping("/orders")
    @Operation(summary = "List all platform orders with optional status, customer, date, and search filters")
    public ResponseEntity<ApiResponse<PageResponse<AdminOrderResponse>>> getOrders(
            @RequestParam(required = false) OrderStatus status,
            @RequestParam(required = false) UUID customerId,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(required = false) String search,
            @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable) {
        PageResponse<AdminOrderResponse> response = adminService.getAllOrders(status, customerId, from, to, search, pageable);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @GetMapping("/orders/{id}")
    @Operation(summary = "Get full order details with items, payments, refunds, and shipments")
    public ResponseEntity<ApiResponse<AdminOrderDetailResponse>> getOrderDetail(@PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.success(adminService.getOrderDetail(id)));
    }

    @PostMapping("/orders/{id}/cancel")
    @Operation(summary = "Cancel an order as administrator and release inventory")
    public ResponseEntity<ApiResponse<OrderResponse>> cancelOrder(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable UUID id,
            @RequestBody(required = false) RejectReasonRequest request) {
        String reason = request != null ? request.getReason() : "Cancelled by administrator";
        return ResponseEntity.ok(ApiResponse.success("Order cancelled",
            adminService.adminCancelOrder(principal.getId(), id, reason)));
    }

    // ── Customer Management ──────────────────────────────────────
    @GetMapping("/customers")
    @Operation(summary = "List all platform customer accounts with search and status filter")
    public ResponseEntity<ApiResponse<PageResponse<CustomerAccountResponse>>> getCustomers(
            @RequestParam(required = false) UserStatus status,
            @RequestParam(required = false) String search,
            @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable) {
        PageResponse<CustomerAccountResponse> response = adminService.getCustomers(status, search, pageable);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @GetMapping("/customers/{id}")
    @Operation(summary = "Get customer profile, addresses, and recent orders")
    public ResponseEntity<ApiResponse<AdminCustomerDetailResponse>> getCustomerDetail(@PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.success(adminService.getCustomerDetail(id)));
    }

    @PatchMapping("/customers/{id}/status")
    @Operation(summary = "Update customer account status (ACTIVE, SUSPENDED, DELETED)")
    public ResponseEntity<ApiResponse<CustomerAccountResponse>> updateCustomerStatus(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable UUID id,
            @RequestBody Map<String, String> body) {
        CustomerAccountResponse response = adminService.updateCustomerStatus(principal.getId(), id, body.get("status"));
        return ResponseEntity.ok(ApiResponse.success("Customer status updated", response));
    }

    // ── Financial Ledger Audit ───────────────────────────────────
    @GetMapping("/finance/ledger")
    @Operation(summary = "Audit immutable double-entry platform financial ledger")
    public ResponseEntity<ApiResponse<PageResponse<AdminLedgerEntryResponse>>> getFinanceLedger(
            @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable) {
        PageResponse<AdminLedgerEntryResponse> response = adminService.getFinanceLedger(pageable);
        return ResponseEntity.ok(ApiResponse.success(response));
    }
}
