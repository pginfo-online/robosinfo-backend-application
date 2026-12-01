package com.ecommerce.marketplace.wms.controller;

import com.ecommerce.marketplace.common.dto.ApiResponse;
import com.ecommerce.marketplace.common.dto.PageResponse;
import com.ecommerce.marketplace.identity.security.UserPrincipal;
import com.ecommerce.marketplace.wms.security.CurrentStaffService;
import com.ecommerce.marketplace.wms.service.*;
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
 * Warehouse panel API. Every endpoint resolves the caller's warehouse server-side
 * ({@link CurrentStaffService#requireWarehouseId}); resources of other warehouses are 404.
 */
@RestController
@RequestMapping("/api/v1/wms")
@RequiredArgsConstructor
@PreAuthorize("hasRole('WAREHOUSE_STAFF')")
@Tag(name = "Warehouse Panel")
public class WmsController {

    private final CurrentStaffService staff;
    private final WmsDashboardOps dashboard;
    private final WmsInboundOps inbound;
    private final WmsStockOps stock;
    private final WmsOutboundOps outbound;
    private final WmsReturnOps returns;

    private static int size(int s) {
        return Math.max(1, Math.min(s, 100));
    }

    private static int page(int p) {
        return Math.max(0, p);
    }

    // ── Dashboard ───────────────────────────────────────────────────────
    @GetMapping("/dashboard")
    public ResponseEntity<ApiResponse<WmsDashboardOps.Dashboard>> dashboard(@AuthenticationPrincipal UserPrincipal u) {
        return ok(dashboard.dashboard(staff.requireWarehouseId(u)));
    }

    // ── Inbound ─────────────────────────────────────────────────────────
    @GetMapping("/sellers")
    public ResponseEntity<ApiResponse<List<WmsInboundOps.SellerOption>>> sellers(@AuthenticationPrincipal UserPrincipal u,
                                                                              @RequestParam(required = false) String search) {
        staff.requireWarehouseId(u);
        return ok(inbound.sellers(search));
    }

    @GetMapping("/inbound")
    public ResponseEntity<ApiResponse<PageResponse<WmsInboundOps.Grn>>> inbound(@AuthenticationPrincipal UserPrincipal u,
            @RequestParam(required = false) String status, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ok(inbound.list(staff.requireWarehouseId(u), status, page(page), size(size)));
    }

    @GetMapping("/inbound/discrepancies")
    public ResponseEntity<ApiResponse<PageResponse<WmsInboundOps.Discrepancy>>> discrepancies(@AuthenticationPrincipal UserPrincipal u,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ok(inbound.discrepancies(staff.requireWarehouseId(u), page(page), size(size)));
    }

    @GetMapping("/inbound/{id}")
    public ResponseEntity<ApiResponse<WmsInboundOps.Grn>> grn(@AuthenticationPrincipal UserPrincipal u, @PathVariable UUID id) {
        return ok(inbound.get(staff.requireWarehouseId(u), id));
    }

    @PostMapping("/inbound")
    public ResponseEntity<ApiResponse<WmsInboundOps.Grn>> createExpected(@AuthenticationPrincipal UserPrincipal u,
                                                                       @Valid @RequestBody WmsInboundOps.CreateExpectedRequest req) {
        return ok(inbound.createExpected(staff.requireWarehouseId(u), u.getId(), req));
    }

    @PostMapping("/inbound/{id}/receive")
    public ResponseEntity<ApiResponse<WmsInboundOps.Grn>> receive(@AuthenticationPrincipal UserPrincipal u, @PathVariable UUID id,
                                                                @Valid @RequestBody WmsInboundOps.ReceiveRequest req) {
        return ok(inbound.receive(staff.requireWarehouseId(u), u.getId(), id, req));
    }

    @PostMapping("/inbound/{id}/cancel")
    public ResponseEntity<ApiResponse<WmsInboundOps.Grn>> cancelGrn(@AuthenticationPrincipal UserPrincipal u, @PathVariable UUID id) {
        return ok(inbound.cancel(staff.requireWarehouseId(u), id));
    }

    // ── Zones, bins, putaway ────────────────────────────────────────────
    @GetMapping("/zones")
    public ResponseEntity<ApiResponse<List<WmsStockOps.Zone>>> zones(@AuthenticationPrincipal UserPrincipal u) {
        return ok(stock.zones(staff.requireWarehouseId(u)));
    }

    @PostMapping("/zones")
    public ResponseEntity<ApiResponse<WmsStockOps.Zone>> createZone(@AuthenticationPrincipal UserPrincipal u, @Valid @RequestBody WmsStockOps.ZoneRequest req) {
        return ok(stock.createZone(staff.requireWarehouseId(u), req));
    }

    @GetMapping("/bins")
    public ResponseEntity<ApiResponse<PageResponse<WmsStockOps.Bin>>> bins(@AuthenticationPrincipal UserPrincipal u,
            @RequestParam(required = false) String search, @RequestParam(required = false) UUID zoneId,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return ok(stock.bins(staff.requireWarehouseId(u), search, zoneId, page(page), size(size)));
    }

    @PostMapping("/bins")
    public ResponseEntity<ApiResponse<WmsStockOps.Bin>> createBin(@AuthenticationPrincipal UserPrincipal u, @Valid @RequestBody WmsStockOps.BinRequest req) {
        return ok(stock.createBin(staff.requireWarehouseId(u), req));
    }

    @GetMapping("/bins/lookup")
    public ResponseEntity<ApiResponse<WmsStockOps.BinDetail>> bin(@AuthenticationPrincipal UserPrincipal u, @RequestParam String code) {
        return ok(stock.binByCode(staff.requireWarehouseId(u), code));
    }

    @GetMapping("/bins/movements")
    public ResponseEntity<ApiResponse<PageResponse<WmsStockOps.MovementRow>>> movements(@AuthenticationPrincipal UserPrincipal u,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ok(stock.movements(staff.requireWarehouseId(u), page(page), size(size)));
    }

    @GetMapping("/putaway")
    public ResponseEntity<ApiResponse<PageResponse<WmsStockOps.StockRow>>> putawayQueue(@AuthenticationPrincipal UserPrincipal u,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ok(stock.putawayQueue(staff.requireWarehouseId(u), page(page), size(size)));
    }

    @PostMapping("/putaway")
    public ResponseEntity<ApiResponse<WmsStockOps.StockDetail>> putaway(@AuthenticationPrincipal UserPrincipal u, @Valid @RequestBody WmsStockOps.PutawayRequest req) {
        return ok(stock.putaway(staff.requireWarehouseId(u), u.getId(), req));
    }

    @PostMapping("/bins/move")
    public ResponseEntity<ApiResponse<WmsStockOps.StockDetail>> move(@AuthenticationPrincipal UserPrincipal u, @Valid @RequestBody WmsStockOps.MoveRequest req) {
        return ok(stock.move(staff.requireWarehouseId(u), u.getId(), req));
    }

    // ── Inventory ───────────────────────────────────────────────────────
    @GetMapping("/inventory")
    public ResponseEntity<ApiResponse<PageResponse<WmsStockOps.StockRow>>> inventory(@AuthenticationPrincipal UserPrincipal u,
            @RequestParam(required = false) String search, @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ok(stock.stockList(staff.requireWarehouseId(u), search, status, page(page), size(size)));
    }

    @GetMapping("/inventory/sku")
    public ResponseEntity<ApiResponse<List<WmsStockOps.StockRow>>> bySku(@AuthenticationPrincipal UserPrincipal u, @RequestParam String code) {
        return ok(stock.bySku(staff.requireWarehouseId(u), code));
    }

    @GetMapping("/inventory/history")
    public ResponseEntity<ApiResponse<PageResponse<WmsStockOps.LedgerRow>>> history(@AuthenticationPrincipal UserPrincipal u,
            @RequestParam(required = false) UUID inventoryId, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ok(stock.history(staff.requireWarehouseId(u), inventoryId, page(page), size(size)));
    }

    @GetMapping("/inventory/{inventoryId}")
    public ResponseEntity<ApiResponse<WmsStockOps.StockDetail>> stockDetail(@AuthenticationPrincipal UserPrincipal u, @PathVariable UUID inventoryId) {
        return ok(stock.detail(staff.requireWarehouseId(u), inventoryId));
    }

    @PostMapping("/inventory/adjust")
    public ResponseEntity<ApiResponse<WmsStockOps.StockDetail>> adjust(@AuthenticationPrincipal UserPrincipal u, @Valid @RequestBody WmsStockOps.AdjustRequest req) {
        return ok(stock.adjust(staff.requireWarehouseId(u), u.getId(), req));
    }

    @PostMapping("/inventory/cycle-count")
    public ResponseEntity<ApiResponse<WmsStockOps.CycleCountResult>> cycleCount(@AuthenticationPrincipal UserPrincipal u, @Valid @RequestBody WmsStockOps.CycleCountRequest req) {
        return ok(stock.cycleCount(staff.requireWarehouseId(u), u.getId(), req));
    }

    // ── Outbound ────────────────────────────────────────────────────────
    @GetMapping("/shipments")
    public ResponseEntity<ApiResponse<PageResponse<WmsOutboundOps.ShipmentRow>>> shipments(@AuthenticationPrincipal UserPrincipal u,
            @RequestParam(required = false) String stage, @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ok(outbound.shipments(staff.requireWarehouseId(u), stage, search, page(page), size(size)));
    }

    @GetMapping("/shipments/{id}")
    public ResponseEntity<ApiResponse<WmsOutboundOps.ShipmentRow>> shipment(@AuthenticationPrincipal UserPrincipal u, @PathVariable UUID id) {
        return ok(outbound.shipment(staff.requireWarehouseId(u), id));
    }

    @PostMapping("/shipments/{id}/pack")
    public ResponseEntity<ApiResponse<WmsOutboundOps.ShipmentRow>> pack(@AuthenticationPrincipal UserPrincipal u, @PathVariable UUID id,
                                                                      @Valid @RequestBody WmsOutboundOps.PackRequest req) {
        return ok(outbound.pack(staff.requireWarehouseId(u), u.getId(), id, req));
    }

    @PostMapping("/shipments/{id}/handover")
    public ResponseEntity<ApiResponse<WmsOutboundOps.ShipmentRow>> handover(@AuthenticationPrincipal UserPrincipal u, @PathVariable UUID id,
                                                                          @Valid @RequestBody WmsOutboundOps.HandoverRequest req) {
        return ok(outbound.handover(staff.requireWarehouseId(u), u.getId(), id, req));
    }

    @GetMapping("/picklists")
    public ResponseEntity<ApiResponse<PageResponse<WmsOutboundOps.PickList>>> picklists(@AuthenticationPrincipal UserPrincipal u,
            @RequestParam(required = false) String status, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ok(outbound.picklists(staff.requireWarehouseId(u), status, page(page), size(size)));
    }

    @GetMapping("/picklists/{id}")
    public ResponseEntity<ApiResponse<WmsOutboundOps.PickList>> picklist(@AuthenticationPrincipal UserPrincipal u, @PathVariable UUID id) {
        return ok(outbound.picklist(staff.requireWarehouseId(u), id));
    }

    @PostMapping("/picklists")
    public ResponseEntity<ApiResponse<WmsOutboundOps.PickList>> generate(@AuthenticationPrincipal UserPrincipal u,
                                                                       @Valid @RequestBody(required = false) WmsOutboundOps.GenerateRequest req) {
        return ok(outbound.generate(staff.requireWarehouseId(u), u.getId(), req));
    }

    @PostMapping("/picklists/{id}/scan")
    public ResponseEntity<ApiResponse<WmsOutboundOps.PickList>> scan(@AuthenticationPrincipal UserPrincipal u, @PathVariable UUID id,
                                                                   @Valid @RequestBody WmsOutboundOps.ScanRequest req) {
        return ok(outbound.scan(staff.requireWarehouseId(u), u.getId(), id, req));
    }

    // ── Returns ─────────────────────────────────────────────────────────
    @GetMapping("/returns")
    public ResponseEntity<ApiResponse<PageResponse<WmsReturnOps.ReturnRow>>> returns(@AuthenticationPrincipal UserPrincipal u,
            @RequestParam(required = false) String view, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ok(returns.list(staff.requireWarehouseId(u), view, page(page), size(size)));
    }

    @GetMapping("/returns/lookup")
    public ResponseEntity<ApiResponse<WmsReturnOps.ReturnRow>> returnByNumber(@AuthenticationPrincipal UserPrincipal u, @RequestParam String number) {
        return ok(returns.byNumber(staff.requireWarehouseId(u), number));
    }

    @GetMapping("/returns/{id}")
    public ResponseEntity<ApiResponse<WmsReturnOps.ReturnRow>> returnDetail(@AuthenticationPrincipal UserPrincipal u, @PathVariable UUID id) {
        return ok(returns.get(staff.requireWarehouseId(u), id));
    }

    @PostMapping("/returns/{id}/receive")
    public ResponseEntity<ApiResponse<WmsReturnOps.ReturnRow>> receiveReturn(@AuthenticationPrincipal UserPrincipal u, @PathVariable UUID id) {
        return ok(returns.receive(staff.requireWarehouseId(u), id));
    }

    @PostMapping("/returns/{id}/qc")
    public ResponseEntity<ApiResponse<WmsReturnOps.ReturnRow>> qc(@AuthenticationPrincipal UserPrincipal u, @PathVariable UUID id,
                                                                @Valid @RequestBody WmsReturnOps.QcRequest req) {
        return ok(returns.qc(staff.requireWarehouseId(u), u.getId(), id, req));
    }

    // ── Settings ────────────────────────────────────────────────────────
    @GetMapping("/me/profile")
    public ResponseEntity<ApiResponse<WmsDashboardOps.Profile>> profile(@AuthenticationPrincipal UserPrincipal u) {
        return ok(dashboard.profile(u.getId()));
    }

    @PutMapping("/me/profile")
    public ResponseEntity<ApiResponse<WmsDashboardOps.Profile>> updateProfile(@AuthenticationPrincipal UserPrincipal u,
                                                                            @Valid @RequestBody WmsDashboardOps.ProfileRequest req) {
        return ok(dashboard.updateProfile(u.getId(), req));
    }

    @PostMapping("/me/password")
    public ResponseEntity<ApiResponse<Void>> password(@AuthenticationPrincipal UserPrincipal u, @Valid @RequestBody WmsDashboardOps.PasswordRequest req) {
        dashboard.changePassword(u.getId(), req);
        return ResponseEntity.ok(ApiResponse.success("Password changed. Sign in again.", null));
    }

    private static <T> ResponseEntity<ApiResponse<T>> ok(T body) {
        return ResponseEntity.ok(ApiResponse.success(body));
    }
}
