package com.ecommerce.marketplace.order.controller;

import com.ecommerce.marketplace.common.dto.ApiResponse;
import com.ecommerce.marketplace.common.dto.PageResponse;
import com.ecommerce.marketplace.common.exception.ForbiddenException;
import com.ecommerce.marketplace.identity.security.UserPrincipal;
import com.ecommerce.marketplace.order.dto.*;
import com.ecommerce.marketplace.order.model.OrderItemStatus;
import com.ecommerce.marketplace.order.service.OrderService;
import com.ecommerce.marketplace.seller.dto.SellerProfileResponse;
import com.ecommerce.marketplace.seller.service.SellerService;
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

import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/orders")
@RequiredArgsConstructor
@Tag(name = "Orders Management", description = "Endpoints for placing, tracking, and managing customer and seller orders")
public class OrderController {

    private final OrderService orderService;
    private final SellerService sellerService;
    private final com.ecommerce.marketplace.seller.security.CurrentSellerService currentSellerService;

    // ─── Customer Endpoints ──────────────────────────────────────────────

    @PostMapping
    @Operation(summary = "Create an order from active shopping cart (idempotent checkout)")
    public ResponseEntity<ApiResponse<OrderResponse>> createOrder(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody CreateOrderRequest request) {
        OrderResponse response = orderService.createOrderFromCart(principal.getId(), request);
        return ResponseEntity.ok(ApiResponse.success("Order created successfully", response));
    }

    public record CheckoutPreviewRequest(@jakarta.validation.constraints.Size(max = 50) String couponCode) {}

    @PostMapping("/preview")
    @Operation(summary = "Server-calculated checkout totals for the caller's cart (coupon checked, not consumed)")
    public ResponseEntity<ApiResponse<com.ecommerce.marketplace.order.dto.CheckoutPreviewResponse>> previewCheckout(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody(required = false) CheckoutPreviewRequest request) {
        return ResponseEntity.ok(ApiResponse.success(
            orderService.previewCheckout(principal.getId(), request == null ? null : request.couponCode())));
    }

    @GetMapping("/me")
    @Operation(summary = "Get paginated order history for current authenticated customer")
    public ResponseEntity<ApiResponse<PageResponse<OrderResponse>>> getMyOrders(
            @AuthenticationPrincipal UserPrincipal principal,
            @PageableDefault(size = 10) Pageable pageable) {
        PageResponse<OrderResponse> response = orderService.getCustomerOrders(principal.getId(), pageable);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get order details by order ID")
    public ResponseEntity<ApiResponse<OrderResponse>> getOrderById(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable UUID id) {
        OrderResponse response = orderService.getOrderById(id);
        enforceOrderAccess(principal, response);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @GetMapping("/number/{orderNumber}")
    @Operation(summary = "Get order details by order number")
    public ResponseEntity<ApiResponse<OrderResponse>> getOrderByNumber(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable String orderNumber) {
        OrderResponse response = orderService.getOrderByNumber(orderNumber);
        enforceOrderAccess(principal, response);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    private void enforceOrderAccess(UserPrincipal principal, OrderResponse order) {
        if (principal == null) {
            throw new ForbiddenException("Authentication required");
        }
        boolean isPrivileged = principal.getAuthorities().stream()
            .anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority())
                || "ROLE_SUPER_ADMIN".equals(a.getAuthority()));
        if (!isPrivileged && !principal.getId().equals(order.getCustomerId())) {
            throw new com.ecommerce.marketplace.common.exception.ResourceNotFoundException("Order", order.getId().toString());
        }
    }

    @PostMapping("/{id}/cancel")
    @Operation(summary = "Cancel an order before shipment and release reserved inventory")
    public ResponseEntity<ApiResponse<OrderResponse>> cancelOrder(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable UUID id,
            @RequestParam(required = false, defaultValue = "Customer requested cancellation") String reason) {
        OrderResponse response = orderService.cancelOrder(principal.getId(), id, reason);
        return ResponseEntity.ok(ApiResponse.success("Order cancelled", response));
    }

    @PatchMapping("/{id}/status")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Update order status (State machine transition)")
    public ResponseEntity<ApiResponse<OrderResponse>> updateStatus(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable UUID id,
            @Valid @RequestBody OrderStatusUpdateRequest request) {
        OrderResponse response = orderService.adminUpdateOrderStatus(principal.getId(), id, request.getStatus(), request.getReason());
        return ResponseEntity.ok(ApiResponse.success("Order status updated", response));
    }

    // ─── Seller Order Endpoints ──────────────────────────────────────────

    @GetMapping("/seller")
    @PreAuthorize("hasRole('SELLER')")
    @Operation(summary = "Get paginated seller orders filtered by item status and search")
    public ResponseEntity<ApiResponse<PageResponse<SellerOrderResponse>>> getSellerOrders(
            @AuthenticationPrincipal UserPrincipal principal,
            @RequestParam(required = false) OrderItemStatus status,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate from,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate to,
            @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable) {
        var seller = currentSellerService.require(principal);
        java.time.ZoneId ist = java.time.ZoneId.of("Asia/Kolkata");
        PageResponse<SellerOrderResponse> response = orderService.getSellerOrders(
            seller.getId(), status, search,
            from == null ? null : from.atStartOfDay(ist).toInstant(),
            to == null ? null : to.plusDays(1).atStartOfDay(ist).toInstant(),
            pageable);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @GetMapping("/seller/{orderItemId}")
    @PreAuthorize("hasRole('SELLER')")
    @Operation(summary = "Get seller order item details by ID")
    public ResponseEntity<ApiResponse<SellerOrderResponse>> getSellerOrderDetail(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable UUID orderItemId) {
        var seller = currentSellerService.require(principal);
        SellerOrderResponse response = orderService.getSellerOrderDetail(seller.getId(), orderItemId);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PostMapping("/seller/{orderItemId}/pack")
    @PreAuthorize("hasRole('SELLER')")
    @Operation(summary = "Mark seller order item as packed (ready for pickup/dispatch)")
    public ResponseEntity<ApiResponse<SellerOrderResponse>> packOrder(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable UUID orderItemId) {
        var seller = currentSellerService.requireActive(principal);
        SellerOrderResponse response = orderService.packOrderItem(seller.getId(), orderItemId);
        return ResponseEntity.ok(ApiResponse.success("Order packed successfully", response));
    }

    @PostMapping("/seller/{orderItemId}/ship")
    @PreAuthorize("hasRole('SELLER')")
    @Operation(summary = "Mark seller order item as shipped with carrier and tracking info")
    public ResponseEntity<ApiResponse<SellerOrderResponse>> shipOrder(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable UUID orderItemId,
            @Valid @RequestBody ShipOrderRequest request) {
        var seller = currentSellerService.requireActive(principal);
        SellerOrderResponse response = orderService.shipOrderItem(seller.getId(), orderItemId, request);
        return ResponseEntity.ok(ApiResponse.success("Order marked as shipped", response));
    }

    @PostMapping("/seller/{orderItemId}/cancel")
    @PreAuthorize("hasRole('SELLER')")
    @Operation(summary = "Cancel seller order item and release allocated stock")
    public ResponseEntity<ApiResponse<SellerOrderResponse>> cancelSellerOrder(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable UUID orderItemId,
            @RequestBody(required = false) Map<String, String> body) {
        var seller = currentSellerService.requireActive(principal);
        String reason = body != null && body.get("reason") != null ? body.get("reason").trim() : "";
        if (reason.length() < 5 || reason.length() > 500) {
            throw new com.ecommerce.marketplace.common.exception.RequestValidationException(
                "Cancellation reason must be 5-500 characters");
        }
        SellerOrderResponse response = orderService.cancelOrderItem(seller.getId(), orderItemId, reason);
        return ResponseEntity.ok(ApiResponse.success("Order cancelled by seller", response));
    }
}
