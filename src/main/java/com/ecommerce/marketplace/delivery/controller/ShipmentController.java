package com.ecommerce.marketplace.delivery.controller;

import com.ecommerce.marketplace.common.dto.ApiResponse;
import com.ecommerce.marketplace.common.exception.ForbiddenException;
import com.ecommerce.marketplace.delivery.dto.AssignDeliveryPartnerRequest;
import com.ecommerce.marketplace.delivery.dto.DeliveryTrackingResponse;
import com.ecommerce.marketplace.delivery.dto.ShipmentResponse;
import com.ecommerce.marketplace.delivery.service.DeliveryTrackingService;
import com.ecommerce.marketplace.delivery.service.ShipmentService;
import com.ecommerce.marketplace.identity.security.UserPrincipal;
import com.ecommerce.marketplace.order.service.OrderService;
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
@RequestMapping("/api/v1/shipments")
@RequiredArgsConstructor
@Tag(name = "Shipments", description = "Endpoints for managing and tracking order shipments")
public class ShipmentController {

    private final ShipmentService shipmentService;
    private final DeliveryTrackingService trackingService;
    private final OrderService orderService;

    @GetMapping("/{id}")
    @Operation(summary = "Get shipment details by ID")
    public ResponseEntity<ApiResponse<ShipmentResponse>> getShipment(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable UUID id) {
        ShipmentResponse response = shipmentService.getShipmentById(id);
        enforceShipmentAccess(principal, response);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @GetMapping("/order/{orderId}")
    @Operation(summary = "Get all shipments for an order")
    public ResponseEntity<ApiResponse<List<ShipmentResponse>>> getShipmentsByOrderId(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable UUID orderId) {
        if (principal == null) {
            throw new ForbiddenException("Authentication required");
        }
        if (!isPrivileged(principal)) {
            var order = orderService.getOrderById(orderId);
            if (!principal.getId().equals(order.getCustomerId())) {
                throw new com.ecommerce.marketplace.common.exception.ResourceNotFoundException("Order", orderId.toString());
            }
        }
        List<ShipmentResponse> response = shipmentService.getShipmentsByOrderId(orderId);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    private void enforceShipmentAccess(UserPrincipal principal, ShipmentResponse shipment) {
        if (principal == null) {
            throw new ForbiddenException("Authentication required");
        }
        if (isPrivileged(principal)) {
            return;
        }
        if (principal.getId().equals(shipment.getDeliveryPartnerId())) {
            return;
        }
        if (shipment.getOrderId() != null) {
            var order = orderService.getOrderById(shipment.getOrderId());
            if (principal.getId().equals(order.getCustomerId())) {
                return;
            }
        }
        throw new ForbiddenException("Access denied to shipment");
    }

    private boolean isPrivileged(UserPrincipal principal) {
        return principal.getAuthorities().stream()
            .anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority())
                || "ROLE_SUPER_ADMIN".equals(a.getAuthority()));
    }

    @GetMapping("/{id}/tracking")
    @Operation(summary = "Get live tracking info for a shipment (AWB, status, live GPS)")
    public ResponseEntity<ApiResponse<DeliveryTrackingResponse>> getTracking(@PathVariable UUID id) {
        DeliveryTrackingResponse response = trackingService.getTracking(id);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PostMapping("/{id}/assign")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Assign a shipment to a delivery partner agent")
    public ResponseEntity<ApiResponse<ShipmentResponse>> assignPartner(
            @PathVariable UUID id,
            @Valid @RequestBody AssignDeliveryPartnerRequest request) {
        ShipmentResponse response = shipmentService.assignDeliveryPartner(id, request.getDeliveryPartnerId());
        return ResponseEntity.ok(ApiResponse.success("Delivery partner assigned", response));
    }
}
