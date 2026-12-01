package com.ecommerce.marketplace.fulfilment.controller;

import com.ecommerce.marketplace.common.dto.ApiResponse;
import com.ecommerce.marketplace.fulfilment.service.FulfilmentService;
import com.ecommerce.marketplace.fulfilment.service.FulfilmentService.HistoryEntry;
import com.ecommerce.marketplace.fulfilment.service.FulfilmentService.TransitionRequest;
import com.ecommerce.marketplace.fulfilment.service.FulfilmentService.TransitionsView;
import com.ecommerce.marketplace.identity.security.UserPrincipal;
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

/**
 * Role-based status control. The caller's role is resolved from the security context and ownership (admin, warehouse
 * staff of the item's warehouse, assigned delivery partner, owning seller, owning customer); unrelated callers get 404.
 */
@RestController
@RequestMapping("/api/v1/fulfilment")
@RequiredArgsConstructor
@PreAuthorize("isAuthenticated()")
@Tag(name = "Fulfilment status", description = "Allowed status transitions, status changes and history for items and shipments")
public class FulfilmentController {

    private final FulfilmentService service;

    @GetMapping("/items/{id}/transitions")
    @Operation(summary = "Current fulfilment status of an order item and what the caller may change it to")
    public ResponseEntity<ApiResponse<TransitionsView>> itemTransitions(@AuthenticationPrincipal UserPrincipal p, @PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.success("Allowed transitions", service.itemTransitions(p, id)));
    }

    @PostMapping("/items/{id}/transitions")
    @Operation(summary = "Change an order item's fulfilment status (checked by the transition policy)")
    public ResponseEntity<ApiResponse<TransitionsView>> transitionItem(@AuthenticationPrincipal UserPrincipal p, @PathVariable UUID id,
                                                                       @Valid @RequestBody TransitionRequest req) {
        return ResponseEntity.ok(ApiResponse.success("Status updated", service.transitionItem(p, id, req)));
    }

    @PostMapping("/items/{id}/ship-yourself")
    @Operation(summary = "Seller: ship a warehouse-fulfilled item from your own stock (before the warehouse starts picking it)")
    public ResponseEntity<ApiResponse<TransitionsView>> shipYourself(@AuthenticationPrincipal UserPrincipal p, @PathVariable UUID id,
                                                                     @RequestParam(required = false) Long version) {
        return ResponseEntity.ok(ApiResponse.success("You now ship this item yourself", service.shipYourself(p, id, version)));
    }

    @GetMapping("/shipments/{id}/transitions")
    @Operation(summary = "Current fulfilment status of a shipment and what the caller may change it to")
    public ResponseEntity<ApiResponse<TransitionsView>> shipmentTransitions(@AuthenticationPrincipal UserPrincipal p, @PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.success("Allowed transitions", service.shipmentTransitions(p, id)));
    }

    @PostMapping("/shipments/{id}/transitions")
    @Operation(summary = "Change a shipment's fulfilment status (checked by the transition policy)")
    public ResponseEntity<ApiResponse<TransitionsView>> transitionShipment(@AuthenticationPrincipal UserPrincipal p, @PathVariable UUID id,
                                                                           @Valid @RequestBody TransitionRequest req) {
        return ResponseEntity.ok(ApiResponse.success("Status updated", service.transitionShipment(p, id, req)));
    }

    @GetMapping("/items/{id}/history")
    public ResponseEntity<ApiResponse<List<HistoryEntry>>> itemHistory(@AuthenticationPrincipal UserPrincipal p, @PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.success("History", service.itemHistory(p, id)));
    }

    @GetMapping("/shipments/{id}/history")
    public ResponseEntity<ApiResponse<List<HistoryEntry>>> shipmentHistory(@AuthenticationPrincipal UserPrincipal p, @PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.success("History", service.shipmentHistory(p, id)));
    }

    @GetMapping("/orders/{id}/history")
    @Operation(summary = "Order history: full for admins, own items for sellers/warehouse, a reason-free timeline for the customer")
    public ResponseEntity<ApiResponse<List<HistoryEntry>>> orderHistory(@AuthenticationPrincipal UserPrincipal p, @PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.success("History", service.orderHistory(p, id)));
    }
}
