package com.ecommerce.marketplace.wms.service;

import com.ecommerce.marketplace.common.dto.PageResponse;
import com.ecommerce.marketplace.common.exception.BusinessRuleException;
import com.ecommerce.marketplace.common.exception.ResourceNotFoundException;
import com.ecommerce.marketplace.delivery.model.Shipment;
import com.ecommerce.marketplace.delivery.model.ShipmentItem;
import com.ecommerce.marketplace.delivery.model.ShipmentStatus;
import com.ecommerce.marketplace.delivery.repository.ShipmentRepository;
import com.ecommerce.marketplace.inventory.model.Inventory;
import com.ecommerce.marketplace.inventory.repository.InventoryRepository;
import com.ecommerce.marketplace.order.model.Order;
import com.ecommerce.marketplace.order.model.OrderItem;
import com.ecommerce.marketplace.order.model.OrderItemStatus;
import com.ecommerce.marketplace.order.model.OrderStatus;
import com.ecommerce.marketplace.order.repository.OrderItemRepository;
import com.ecommerce.marketplace.order.repository.OrderRepository;
import com.ecommerce.marketplace.warehouse.model.*;
import com.ecommerce.marketplace.warehouse.repository.PackingSlipRepository;
import com.ecommerce.marketplace.warehouse.repository.PicklistRepository;
import com.ecommerce.marketplace.warehouse.repository.WarehouseRepository;
import jakarta.validation.constraints.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

import static com.ecommerce.marketplace.wms.service.WmsInboundOps.blankToNull;
import static com.ecommerce.marketplace.wms.service.WmsInboundOps.number;

/**
 * Outbound for one warehouse: paid order items fulfilled from this warehouse become shipments, then
 * pick lists (scan SKU + bin), packing slips, and courier handover. Order item and shipment status changes go
 * through {@link OrderItemStatus#canTransitionTo}, {@link OrderStatus#canTransitionTo} and {@link ShipmentStatus#canTransitionTo}.
 */
@Service
@RequiredArgsConstructor
public class WmsOutboundOps {

    private final com.ecommerce.marketplace.fulfilment.service.FulfilmentService fulfilmentService;
    private final NamedParameterJdbcTemplate sql;
    private final WmsStock stock;
    private final ShipmentRepository shipmentRepository;
    private final OrderRepository orderRepository;
    private final OrderItemRepository orderItemRepository;
    private final PicklistRepository picklistRepository;
    private final PackingSlipRepository packingSlipRepository;
    private final WarehouseRepository warehouseRepository;
    private final InventoryRepository inventoryRepository;

    // ── DTOs ────────────────────────────────────────────────────────────
    public record GenerateRequest(@Size(max = 100) List<UUID> shipmentIds) {}
    public record ScanRequest(@NotBlank(message = "Scan the SKU") @Size(max = 100) String sku,
                              @Size(max = 100) String binCode,
                              @Min(1) @Max(1000) Integer qty) {}
    public record PackRequest(@NotNull(message = "Weight is required") @Min(value = 1, message = "Weight must be at least 1 g") @Max(100000) Integer weightGrams,
                              @DecimalMin("0.1") @DecimalMax("999.99") BigDecimal lengthCm,
                              @DecimalMin("0.1") @DecimalMax("999.99") BigDecimal widthCm,
                              @DecimalMin("0.1") @DecimalMax("999.99") BigDecimal heightCm,
                              @Size(max = 50) String boxType) {}
    public record HandoverRequest(@NotBlank(message = "Courier is required") @Size(min = 2, max = 100) String carrierName,
                                  @NotBlank(message = "Tracking number is required") @Size(max = 100)
                                  @Pattern(regexp = "^[A-Za-z0-9][A-Za-z0-9 ./_-]*$", message = "Tracking number: letters, numbers, space, dot, slash, dash, underscore") String trackingNumber,
                                  @Size(max = 500) @Pattern(regexp = "^$|^https?://\\S+$", message = "Tracking link must start with http:// or https://") String trackingUrl) {}

    public record ShipmentLine(UUID orderItemId, UUID variantId, String sku, String title, int qty, int picked) {}
    public record ShipmentRow(UUID id, String awbNumber, String orderNumber, String sellerName, String stage, String status,
                              String recipient, String city, int units, String picklistNumber, String slipNumber,
                              String carrierName, String trackingNumber, Instant createdAt, List<ShipmentLine> items) {}
    public record PickLine(UUID id, UUID shipmentId, String awbNumber, String sku, String title, String binCode,
                           int qtyToPick, int qtyPicked, boolean verified) {}
    public record PickList(UUID id, String picklistNumber, String status, Instant createdAt, int lines, int unitsToPick,
                           int unitsPicked, List<PickLine> items) {}

    // ── Reads ───────────────────────────────────────────────────────────
    private static final String STAGE = """
        CASE
          WHEN s.status IN ('CANCELLED') THEN 'CANCELLED'
          WHEN s.status NOT IN ('CREATED') THEN 'DISPATCHED'
          WHEN ps.id IS NOT NULL THEN 'PACKED'
          WHEN pk.shipment_id IS NULL THEN 'READY'
          WHEN pk.unverified = 0 THEN 'PICKED'
          ELSE 'PICKING'
        END
        """;
    private static final String SHIPMENTS_FROM = """
        FROM shipping_schema.shipments s
        JOIN order_schema.orders o ON o.id = s.order_id
        LEFT JOIN seller_schema.sellers se ON se.id = s.seller_id
        LEFT JOIN warehouse_schema.packing_slips ps ON ps.shipment_id = s.id
        LEFT JOIN (SELECT pi.shipment_id, MAX(p.picklist_number) AS picklist_number,
                          SUM(CASE WHEN pi.is_verified THEN 0 ELSE 1 END) AS unverified
                   FROM warehouse_schema.picklist_items pi JOIN warehouse_schema.picklists p ON p.id = pi.picklist_id
                   WHERE p.status <> 'CANCELLED' GROUP BY pi.shipment_id) pk ON pk.shipment_id = s.id
        WHERE s.warehouse_id = :w
        """;

    @Transactional(readOnly = true)
    public PageResponse<ShipmentRow> shipments(UUID w, String stage, String search, int page, int size) {
        MapSqlParameterSource p = new MapSqlParameterSource("w", w).addValue("st", blankToNull(stage)).addValue("q", blankToNull(search))
            .addValue("lim", size).addValue("off", page * size);
        String filter = " AND (CAST(:st AS text) IS NULL OR (" + STAGE + ") = CAST(:st AS text))"
            + " AND (CAST(:q AS text) IS NULL OR UPPER(s.awb_number) LIKE UPPER(CONCAT('%', CAST(:q AS text), '%')) OR UPPER(o.order_number) LIKE UPPER(CONCAT('%', CAST(:q AS text), '%')))";
        Long total = sql.queryForObject("SELECT COUNT(*) " + SHIPMENTS_FROM + filter, p, Long.class);
        List<ShipmentRow> rows = sql.query("SELECT s.id, s.awb_number, o.order_number, se.business_name, " + STAGE + " AS stage, s.status, "
                + "s.shipping_address_snapshot, pk.picklist_number, ps.slip_number, s.carrier_name, s.created_at "
                + SHIPMENTS_FROM + filter + " ORDER BY s.created_at ASC LIMIT :lim OFFSET :off", p,
            (rs, i) -> {
                String addr = rs.getString(7);
                return new ShipmentRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                    rs.getString(6), jsonField(addr, "recipientName", "fullName", "name"), jsonField(addr, "city"), 0, rs.getString(8),
                    rs.getString(9), "INTERNAL_FLEET".equals(rs.getString(10)) ? null : rs.getString(10), null,
                    rs.getTimestamp(11).toInstant(), List.of());
            });
        List<ShipmentRow> data = rows.stream().map(r -> withItems(r)).toList();
        long t = total == null ? 0 : total;
        return new PageResponse<>(data, t, null, (long) (page + 1) * size < t);
    }

    @Transactional(readOnly = true)
    public ShipmentRow shipment(UUID w, UUID id) {
        MapSqlParameterSource p = new MapSqlParameterSource("w", w).addValue("id", id);
        List<ShipmentRow> rows = sql.query("SELECT s.id, s.awb_number, o.order_number, se.business_name, " + STAGE + " AS stage, s.status, "
                + "s.shipping_address_snapshot, pk.picklist_number, ps.slip_number, s.carrier_name, s.created_at "
                + SHIPMENTS_FROM + " AND s.id = :id", p,
            (rs, i) -> {
                String addr = rs.getString(7);
                return new ShipmentRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                    rs.getString(6), jsonField(addr, "recipientName", "fullName", "name"), jsonField(addr, "city"), 0, rs.getString(8),
                    rs.getString(9), "INTERNAL_FLEET".equals(rs.getString(10)) ? null : rs.getString(10), null,
                    rs.getTimestamp(11).toInstant(), List.of());
            });
        if (rows.isEmpty()) throw new ResourceNotFoundException("Shipment", id.toString());
        return withItems(rows.get(0));
    }

    private ShipmentRow withItems(ShipmentRow r) {
        List<ShipmentLine> lines = sql.query("""
            SELECT si.order_item_id, si.variant_id, v.sku, pr.title, si.qty,
                   COALESCE((SELECT SUM(pi.qty_picked) FROM warehouse_schema.picklist_items pi WHERE pi.order_item_id = si.order_item_id), 0)
            FROM shipping_schema.shipment_items si
            LEFT JOIN catalog_schema.product_variants v ON v.id = si.variant_id
            LEFT JOIN catalog_schema.products pr ON pr.id = v.product_id
            WHERE si.shipment_id = :id ORDER BY v.sku
            """, new MapSqlParameterSource("id", r.id()),
            (rs, i) -> new ShipmentLine(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4), rs.getInt(5), rs.getInt(6)));
        List<String> tracking = sql.queryForList("""
            SELECT oi.tracking_number FROM order_schema.order_items oi JOIN shipping_schema.shipment_items si ON si.order_item_id = oi.id
            WHERE si.shipment_id = :id AND oi.tracking_number IS NOT NULL LIMIT 1
            """, new MapSqlParameterSource("id", r.id()), String.class);
        return new ShipmentRow(r.id(), r.awbNumber(), r.orderNumber(), r.sellerName(), r.stage(), r.status(), r.recipient(), r.city(),
            lines.stream().mapToInt(ShipmentLine::qty).sum(), r.picklistNumber(), r.slipNumber(), r.carrierName(),
            tracking.isEmpty() ? null : tracking.get(0), r.createdAt(), lines);
    }

    @Transactional(readOnly = true)
    public PageResponse<PickList> picklists(UUID w, String status, int page, int size) {
        MapSqlParameterSource p = new MapSqlParameterSource("w", w).addValue("st", blankToNull(status)).addValue("lim", size).addValue("off", page * size);
        String where = " WHERE p.warehouse_id = :w AND (CAST(:st AS text) IS NULL OR p.status = CAST(:st AS text)) ";
        Long total = sql.queryForObject("SELECT COUNT(*) FROM warehouse_schema.picklists p" + where, p, Long.class);
        List<UUID> ids = sql.queryForList("SELECT p.id FROM warehouse_schema.picklists p" + where
            + " ORDER BY CASE p.status WHEN 'IN_PROGRESS' THEN 0 WHEN 'GENERATED' THEN 1 ELSE 2 END, p.created_at DESC LIMIT :lim OFFSET :off", p, UUID.class);
        List<PickList> data = ids.stream().map(id -> picklist(w, id)).toList();
        long t = total == null ? 0 : total;
        return new PageResponse<>(data, t, null, (long) (page + 1) * size < t);
    }

    @Transactional(readOnly = true)
    public PickList picklist(UUID w, UUID id) {
        MapSqlParameterSource p = new MapSqlParameterSource("w", w).addValue("id", id);
        List<Object[]> head = sql.query("SELECT p.id, p.picklist_number, p.status, p.created_at FROM warehouse_schema.picklists p WHERE p.id = :id AND p.warehouse_id = :w",
            p, (rs, i) -> new Object[]{rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getTimestamp(4).toInstant()});
        if (head.isEmpty()) throw new ResourceNotFoundException("Pick list", id.toString());
        List<PickLine> lines = sql.query("""
            SELECT pi.id, pi.shipment_id, s.awb_number, v.sku, pr.title, l.barcode, pi.qty_to_pick, pi.qty_picked, pi.is_verified
            FROM warehouse_schema.picklist_items pi
            JOIN shipping_schema.shipments s ON s.id = pi.shipment_id
            LEFT JOIN warehouse_schema.warehouse_locations l ON l.id = pi.location_id
            LEFT JOIN catalog_schema.product_variants v ON v.id = pi.variant_id
            LEFT JOIN catalog_schema.products pr ON pr.id = v.product_id
            WHERE pi.picklist_id = :id ORDER BY pi.is_verified, l.barcode NULLS LAST, v.sku
            """, p, (rs, i) -> new PickLine(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getInt(7), rs.getInt(8), rs.getBoolean(9)));
        Object[] h = head.get(0);
        return new PickList((UUID) h[0], (String) h[1], (String) h[2], (Instant) h[3], lines.size(),
            lines.stream().mapToInt(PickLine::qtyToPick).sum(), lines.stream().mapToInt(PickLine::qtyPicked).sum(), lines);
    }

    // ── Writes ──────────────────────────────────────────────────────────
    @Transactional
    public PickList generate(UUID w, UUID staffId, GenerateRequest req) {
        List<UUID> candidates = sql.queryForList("SELECT s.id " + SHIPMENTS_FROM + " AND (" + STAGE + ") = 'READY' ORDER BY s.created_at",
            new MapSqlParameterSource("w", w), UUID.class);
        List<UUID> chosen = candidates;
        if (req != null && req.shipmentIds() != null && !req.shipmentIds().isEmpty()) {
            Set<UUID> ready = new HashSet<>(candidates);
            for (UUID id : req.shipmentIds()) {
                if (!ready.contains(id)) throw new BusinessRuleException("Shipment " + id + " isn't ready to pick in this warehouse", "SHIPMENT_NOT_READY");
            }
            chosen = req.shipmentIds();
        }
        if (chosen.isEmpty()) throw new BusinessRuleException("No paid orders are waiting to be picked", "NO_ELIGIBLE_SHIPMENTS");
        Warehouse warehouse = warehouseRepository.findById(w).orElseThrow(() -> new ResourceNotFoundException("Warehouse", w.toString()));
        Picklist pl = Picklist.builder().picklistNumber(number("PKL")).warehouse(warehouse).status(PicklistStatus.GENERATED).assignedStaffId(staffId).build();
        for (Shipment s : shipmentRepository.findAllById(chosen)) {
            Set<UUID> live = orderItemRepository.findAllById(s.getItems().stream().map(ShipmentItem::getOrderItemId).toList()).stream()
                .filter(oi -> oi.getStatus() != OrderItemStatus.CANCELLED).map(OrderItem::getId).collect(java.util.stream.Collectors.toSet());
            for (ShipmentItem si : s.getItems()) {
                if (!live.contains(si.getOrderItemId())) continue; // cancelled before picking
                UUID bin = inventoryRepository.findByVariantIdAndSellerId(si.getVariantId(), s.getSellerId())
                    .filter(inv -> w.equals(inv.getWarehouseId())).map(inv -> stock.bestBin(inv.getId())).orElse(null);
                pl.getItems().add(PicklistItem.builder().picklist(pl).shipment(s).orderItemId(si.getOrderItemId()).variantId(si.getVariantId())
                    .locationId(bin).qtyToPick(si.getQty()).qtyPicked(0).isVerified(false).build());
            }
        }
        if (pl.getItems().isEmpty()) throw new BusinessRuleException("Every item on the chosen shipments was cancelled", "NO_ELIGIBLE_SHIPMENTS");
        pl = picklistRepository.saveAndFlush(pl);
        return picklist(w, pl.getId());
    }

    /** One scan: the SKU must match an open line; units come off the scanned (or suggested) bin. */
    @Transactional
    public PickList scan(UUID w, UUID staffId, UUID picklistId, ScanRequest req) {
        Picklist pl = picklistRepository.findById(picklistId).orElseThrow(() -> new ResourceNotFoundException("Pick list", picklistId.toString()));
        if (!w.equals(pl.getWarehouse().getId())) throw new ResourceNotFoundException("Pick list", picklistId.toString());
        if (pl.getStatus() == PicklistStatus.PICKED || pl.getStatus() == PicklistStatus.CANCELLED) {
            throw new BusinessRuleException("This pick list is already " + pl.getStatus(), "PICKLIST_CLOSED");
        }
        String sku = req.sku().trim();
        UUID scannedBin = blankToNull(req.binCode()) == null ? null : stock.requireBin(w, req.binCode());
        int qty = req.qty() == null ? 1 : req.qty();
        List<UUID> variantIds = sql.queryForList("SELECT id FROM catalog_schema.product_variants WHERE UPPER(sku) = UPPER(:s)",
            new MapSqlParameterSource("s", sku), UUID.class);
        PicklistItem line = pl.getItems().stream()
            .filter(i -> !Boolean.TRUE.equals(i.getIsVerified()) && variantIds.contains(i.getVariantId()))
            .findFirst()
            .orElseThrow(() -> new BusinessRuleException("SKU " + sku + " isn't on this pick list or is already picked", "SKU_NOT_ON_PICKLIST"));
        int remaining = line.getQtyToPick() - line.getQtyPicked();
        if (qty > remaining) throw new BusinessRuleException("Only " + remaining + " more unit(s) needed for this line", "OVER_PICK");
        UUID bin = scannedBin != null ? scannedBin : line.getLocationId();
        if (bin == null) throw new BusinessRuleException("Scan the bin you're picking from", "BIN_REQUIRED");
        Inventory inv = inventoryRepository.findByVariantIdAndSellerId(line.getVariantId(), line.getShipment().getSellerId())
            .filter(i -> w.equals(i.getWarehouseId()))
            .orElseThrow(() -> new BusinessRuleException("No stock record for this SKU in this warehouse", "INVENTORY_NOT_FOUND"));
        Shipment pickedShipment = line.getShipment();
        com.ecommerce.marketplace.fulfilment.model.FulfilmentStatus before = fulfilmentService.statusOf(pickedShipment);
        stock.changeBin(w, bin, inv.getId(), -qty, "PICK", pl.getPicklistNumber(), null, staffId);
        line.setLocationId(bin);
        line.setQtyPicked(line.getQtyPicked() + qty);
        if (line.getQtyPicked() >= line.getQtyToPick()) line.setIsVerified(true);
        boolean all = pl.getItems().stream().allMatch(i -> Boolean.TRUE.equals(i.getIsVerified()));
        pl.setStatus(all ? PicklistStatus.PICKED : PicklistStatus.IN_PROGRESS);
        picklistRepository.saveAndFlush(pl);
        if (before == com.ecommerce.marketplace.fulfilment.model.FulfilmentStatus.PLACED && fulfilmentService.statusOf(pickedShipment) == com.ecommerce.marketplace.fulfilment.model.FulfilmentStatus.PICKED) {
            fulfilmentService.recordPicked(new com.ecommerce.marketplace.fulfilment.service.FulfilmentService.Actor(staffId, com.ecommerce.marketplace.fulfilment.model.ActorRole.WAREHOUSE_STAFF), pickedShipment);
        }
        return picklist(w, picklistId);
    }

    @Transactional
    public ShipmentRow pack(UUID w, UUID staffId, UUID shipmentId, PackRequest req) {
        Shipment s = owned(w, shipmentId);
        if (s.getStatus() != ShipmentStatus.CREATED) throw new BusinessRuleException("Shipment is already " + s.getStatus(), "SHIPMENT_NOT_PACKABLE");
        if (packingSlipRepository.findByShipmentId(s.getId()).isPresent()) throw new BusinessRuleException("Shipment is already packed", "ALREADY_PACKED");
        Integer open = sql.queryForObject("""
            SELECT COUNT(*) FROM shipping_schema.shipment_items si
            JOIN order_schema.order_items oi ON oi.id = si.order_item_id
            WHERE si.shipment_id = :id AND oi.status <> 'CANCELLED'
              AND si.qty > COALESCE((SELECT SUM(pi.qty_picked) FROM warehouse_schema.picklist_items pi WHERE pi.order_item_id = si.order_item_id), 0)
            """, new MapSqlParameterSource("id", s.getId()), Integer.class);
        if (open != null && open > 0) throw new BusinessRuleException("Pick every item before packing", "NOT_PICKED");
        Order order = orderRepository.findById(s.getOrderId()).orElseThrow(() -> new ResourceNotFoundException("Order", s.getOrderId().toString()));
        if (order.getStatus() != OrderStatus.PAID && order.getStatus() != OrderStatus.PROCESSING) {
            throw new BusinessRuleException("Only paid orders can be packed", "ORDER_NOT_PAID");
        }
        List<OrderItem> live = orderItemRepository.findAllById(s.getItems().stream().map(ShipmentItem::getOrderItemId).toList()).stream()
            .filter(i -> i.getStatus() != OrderItemStatus.CANCELLED).toList();
        if (live.isEmpty()) throw new BusinessRuleException("Every item on this shipment was cancelled", "SHIPMENT_CANCELLED");
        fulfilmentService.transitionShipmentAs(new com.ecommerce.marketplace.fulfilment.service.FulfilmentService.Actor(staffId, com.ecommerce.marketplace.fulfilment.model.ActorRole.WAREHOUSE_STAFF), s.getId(),
            com.ecommerce.marketplace.fulfilment.service.FulfilmentService.TransitionRequest.to(com.ecommerce.marketplace.fulfilment.model.FulfilmentStatus.PACKED, null), true);
        packingSlipRepository.saveAndFlush(PackingSlip.builder().slipNumber(number("PAK")).shipment(s).packageWeightGrams(req.weightGrams())
            .lengthCm(req.lengthCm()).widthCm(req.widthCm()).heightCm(req.heightCm()).boxType(blankToNull(req.boxType()))
            .packedBy(staffId).packedAt(Instant.now()).build());
        return shipment(w, s.getId());
    }

    @Transactional
    public ShipmentRow handover(UUID w, UUID staffId, UUID shipmentId, HandoverRequest req) {
        Shipment s = owned(w, shipmentId);
        fulfilmentService.transitionShipmentAs(new com.ecommerce.marketplace.fulfilment.service.FulfilmentService.Actor(staffId, com.ecommerce.marketplace.fulfilment.model.ActorRole.WAREHOUSE_STAFF), s.getId(),
            new com.ecommerce.marketplace.fulfilment.service.FulfilmentService.TransitionRequest(com.ecommerce.marketplace.fulfilment.model.FulfilmentStatus.SHIPPED, null, req.carrierName(), req.trackingNumber(),
                blankToNull(req.trackingUrl()), null, null), false);
        return shipment(w, s.getId());
    }

    // ── helpers ─────────────────────────────────────────────────────────
    private Shipment owned(UUID w, UUID id) {
        Shipment s = shipmentRepository.findById(id).orElseThrow(() -> new ResourceNotFoundException("Shipment", id.toString()));
        if (!w.equals(s.getWarehouseId())) throw new ResourceNotFoundException("Shipment", id.toString());
        return s;
    }


    private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper();

    static String jsonField(String json, String... keys) {
        if (json == null || json.isBlank()) return null;
        try {
            var node = JSON.readTree(json);
            for (String k : keys) if (node.hasNonNull(k) && !node.get(k).asText().isBlank()) return node.get(k).asText();
        } catch (Exception ignored) {
            // address snapshot isn't JSON; show nothing rather than raw text
        }
        return null;
    }
}
