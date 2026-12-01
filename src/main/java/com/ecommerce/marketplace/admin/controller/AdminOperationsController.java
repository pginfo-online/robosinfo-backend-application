package com.ecommerce.marketplace.admin.controller;

import com.ecommerce.marketplace.admin.dto.*;
import com.ecommerce.marketplace.admin.service.AdminOperationsService;
import com.ecommerce.marketplace.common.dto.ApiResponse;
import com.ecommerce.marketplace.common.dto.PageResponse;
import com.ecommerce.marketplace.delivery.dto.ShipmentResponse;
import com.ecommerce.marketplace.delivery.model.ShipmentStatus;
import com.ecommerce.marketplace.finance.dto.SettlementResponse;
import com.ecommerce.marketplace.finance.model.SettlementStatus;
import com.ecommerce.marketplace.identity.security.UserPrincipal;
import com.ecommerce.marketplace.inventory.dto.AdjustStockRequest;
import com.ecommerce.marketplace.inventory.dto.InventoryDetailResponse;
import com.ecommerce.marketplace.inventory.dto.InventoryStockResponse;
import com.ecommerce.marketplace.inventory.dto.StockAuditLogResponse;
import com.ecommerce.marketplace.notification.dto.NotificationResponse;
import com.ecommerce.marketplace.notification.model.NotificationChannel;
import com.ecommerce.marketplace.payment.dto.RefundRequest;
import com.ecommerce.marketplace.payment.dto.RefundResponse;
import com.ecommerce.marketplace.payment.model.PaymentStatus;
import com.ecommerce.marketplace.payment.model.RefundStatus;
import com.ecommerce.marketplace.returns.dto.ReturnResponse;
import com.ecommerce.marketplace.returns.model.ReturnStatus;
import com.ecommerce.marketplace.review.dto.ReviewResponse;
import com.ecommerce.marketplace.review.model.ReviewStatus;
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

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
@Tag(name = "Admin Operations", description = "Admin oversight for payments, refunds, returns, inventory, shipments, finance, reviews, notifications, and carts")
public class AdminOperationsController {

    private final AdminOperationsService operationsService;

    // ── Payments, Refunds & Webhooks ─────────────────────────────
    @GetMapping("/payments")
    @Operation(summary = "List payment intents with status, order, and gateway ID search filters")
    public ResponseEntity<ApiResponse<PageResponse<AdminPaymentResponse>>> getPayments(
            @RequestParam(required = false) PaymentStatus status,
            @RequestParam(required = false) UUID orderId,
            @RequestParam(required = false) String search,
            @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable) {
        return ResponseEntity.ok(ApiResponse.success(operationsService.getPayments(status, orderId, search, pageable)));
    }

    @GetMapping("/payments/{id}")
    @Operation(summary = "Get payment intent details")
    public ResponseEntity<ApiResponse<AdminPaymentResponse>> getPaymentById(@PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.success(operationsService.getPaymentById(id)));
    }

    @GetMapping("/refunds")
    @Operation(summary = "List all refunds with status filter")
    public ResponseEntity<ApiResponse<PageResponse<AdminRefundResponse>>> getRefunds(
            @RequestParam(required = false) RefundStatus status,
            @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable) {
        return ResponseEntity.ok(ApiResponse.success(operationsService.getRefunds(status, pageable)));
    }

    @PostMapping("/refunds")
    @Operation(summary = "Initiate a refund for a captured payment")
    public ResponseEntity<ApiResponse<RefundResponse>> initiateRefund(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody RefundRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Refund initiated", operationsService.initiateRefund(principal.getId(), request)));
    }

    @GetMapping("/webhooks")
    @Operation(summary = "Inspect inbound payment gateway webhook event logs")
    public ResponseEntity<ApiResponse<PageResponse<AdminWebhookResponse>>> getWebhooks(
            @PageableDefault(size = 20, sort = "receivedAt", direction = Sort.Direction.DESC) Pageable pageable) {
        return ResponseEntity.ok(ApiResponse.success(operationsService.getWebhookEvents(pageable)));
    }

    // ── Returns Oversight ────────────────────────────────────────
    @GetMapping("/returns")
    @Operation(summary = "List all return requests with optional status filter")
    public ResponseEntity<ApiResponse<PageResponse<ReturnResponse>>> getReturns(
            @RequestParam(required = false) ReturnStatus status,
            @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable) {
        return ResponseEntity.ok(ApiResponse.success(operationsService.getReturns(status, pageable)));
    }

    // ── Cross-Seller Inventory ───────────────────────────────────
    @GetMapping("/inventory")
    @Operation(summary = "List cross-seller inventory stock levels")
    public ResponseEntity<ApiResponse<PageResponse<InventoryDetailResponse>>> getInventory(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String search,
            @PageableDefault(size = 20, sort = "updatedAt", direction = Sort.Direction.DESC) Pageable pageable) {
        return ResponseEntity.ok(ApiResponse.success(operationsService.getAllInventory(status, search, pageable)));
    }

    @GetMapping("/inventory/logs")
    @Operation(summary = "List cross-seller inventory audit ledger entries")
    public ResponseEntity<ApiResponse<PageResponse<StockAuditLogResponse>>> getInventoryLogs(
            @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable) {
        return ResponseEntity.ok(ApiResponse.success(operationsService.getAllInventoryLogs(pageable)));
    }

    @PostMapping("/inventory/adjust")
    @Operation(summary = "Adjust inventory quantity for a seller variant")
    public ResponseEntity<ApiResponse<InventoryStockResponse>> adjustStock(
            @AuthenticationPrincipal UserPrincipal principal,
            @RequestParam UUID sellerId,
            @Valid @RequestBody AdjustStockRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Inventory adjusted",
            operationsService.adjustSellerStock(principal.getId(), sellerId, request)));
    }

    @PutMapping("/inventory/{id}/safety-stock")
    @Operation(summary = "Update inventory safety buffer threshold")
    public ResponseEntity<ApiResponse<Void>> updateSafetyStock(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable UUID id,
            @RequestBody Map<String, Integer> body) {
        operationsService.updateInventorySafetyStock(principal.getId(), id, body.getOrDefault("safetyStock", 10));
        return ResponseEntity.ok(ApiResponse.success("Safety stock threshold updated", null));
    }

    // ── Shipments & Delivery Partners ────────────────────────────
    @GetMapping("/shipments")
    @Operation(summary = "List all shipments with status filter")
    public ResponseEntity<ApiResponse<PageResponse<ShipmentResponse>>> getShipments(
            @RequestParam(required = false) ShipmentStatus status,
            @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable) {
        return ResponseEntity.ok(ApiResponse.success(operationsService.getShipments(status, pageable)));
    }

    @GetMapping("/delivery-partners")
    @Operation(summary = "List delivery partner accounts for shipment assignment")
    public ResponseEntity<ApiResponse<List<AdminUserSummaryResponse>>> getDeliveryPartners() {
        return ResponseEntity.ok(ApiResponse.success(operationsService.getDeliveryPartners()));
    }

    // ── Finance & Settlements ────────────────────────────────────
    @GetMapping("/finance/overview")
    @Operation(summary = "Get marketplace-wide finance overview")
    public ResponseEntity<ApiResponse<AdminFinanceOverviewResponse>> getFinanceOverview() {
        return ResponseEntity.ok(ApiResponse.success(operationsService.getAdminFinanceOverview()));
    }

    @GetMapping("/finance/accounts")
    @Operation(summary = "List all ledger accounts and balances")
    public ResponseEntity<ApiResponse<List<AdminLedgerAccountResponse>>> getLedgerAccounts() {
        return ResponseEntity.ok(ApiResponse.success(operationsService.getLedgerAccounts()));
    }

    @GetMapping("/finance/settlements")
    @Operation(summary = "List seller settlements across the marketplace")
    public ResponseEntity<ApiResponse<PageResponse<SettlementResponse>>> getSettlements(
            @RequestParam(required = false) SettlementStatus status,
            @RequestParam(required = false) UUID sellerId,
            @PageableDefault(size = 20) Pageable pageable) {
        return ResponseEntity.ok(ApiResponse.success(operationsService.getSettlements(status, sellerId, pageable)));
    }

    @PostMapping("/finance/settlements/generate")
    @Operation(summary = "Generate a seller payout settlement")
    public ResponseEntity<ApiResponse<SettlementResponse>> generateSettlement(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody AdminSettlementGenerateRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Settlement generated",
            operationsService.generateSettlement(principal.getId(), request)));
    }

    @PostMapping("/finance/settlements/{id}/approve")
    @Operation(summary = "Approve a calculated seller settlement")
    public ResponseEntity<ApiResponse<SettlementResponse>> approveSettlement(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.success("Settlement approved",
            operationsService.approveSettlement(principal.getId(), id)));
    }

    @PostMapping("/finance/settlements/{id}/pay")
    @Operation(summary = "Record payout reference and mark settlement PAID")
    public ResponseEntity<ApiResponse<SettlementResponse>> paySettlement(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable UUID id,
            @Valid @RequestBody AdminSettlementPayRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Settlement paid",
            operationsService.paySettlement(principal.getId(), id, request.getPayoutReference())));
    }

    // ── Reviews Moderation ───────────────────────────────────────
    @GetMapping("/reviews")
    @Operation(summary = "List product reviews with status, rating, and search filter")
    public ResponseEntity<ApiResponse<PageResponse<ReviewResponse>>> getReviews(
            @RequestParam(required = false) ReviewStatus status,
            @RequestParam(required = false) Integer rating,
            @RequestParam(required = false) String search,
            @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable) {
        return ResponseEntity.ok(ApiResponse.success(operationsService.getReviews(status, rating, search, pageable)));
    }

    @PatchMapping("/reviews/{id}/status")
    @Operation(summary = "Approve, flag, or reject a customer review")
    public ResponseEntity<ApiResponse<ReviewResponse>> moderateReview(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable UUID id,
            @RequestBody Map<String, String> body) {
        ReviewStatus status = ReviewStatus.valueOf(body.getOrDefault("status", "FLAGGED").toUpperCase());
        String reason = body.get("reason");
        return ResponseEntity.ok(ApiResponse.success("Review status updated",
            operationsService.moderateReview(principal.getId(), id, status, reason)));
    }

    // ── Notifications ────────────────────────────────────────────
    @GetMapping("/notifications")
    @Operation(summary = "List notification delivery logs")
    public ResponseEntity<ApiResponse<PageResponse<NotificationResponse>>> getNotifications(
            @RequestParam(required = false) NotificationChannel channel,
            @RequestParam(required = false) String search,
            @PageableDefault(size = 20) Pageable pageable) {
        return ResponseEntity.ok(ApiResponse.success(operationsService.getNotificationLogs(channel, search, pageable)));
    }

    @PostMapping("/notifications/send")
    @Operation(summary = "Dispatch an administrative notification to a user")
    public ResponseEntity<ApiResponse<NotificationResponse>> sendNotification(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody AdminSendNotificationRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Notification dispatched",
            operationsService.sendAdminNotification(principal.getId(), request)));
    }

    // ── Read-Only Cart Oversight ─────────────────────────────────
    @GetMapping("/carts")
    @Operation(summary = "Inspect active and abandoned shopping carts (read-only)")
    public ResponseEntity<ApiResponse<PageResponse<AdminCartSummaryResponse>>> getCarts(
            @PageableDefault(size = 20, sort = "updatedAt", direction = Sort.Direction.DESC) Pageable pageable) {
        return ResponseEntity.ok(ApiResponse.success(operationsService.getCarts(pageable)));
    }
}
