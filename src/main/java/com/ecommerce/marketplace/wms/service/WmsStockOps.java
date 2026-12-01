package com.ecommerce.marketplace.wms.service;

import com.ecommerce.marketplace.common.dto.PageResponse;
import com.ecommerce.marketplace.common.exception.BusinessRuleException;
import com.ecommerce.marketplace.common.exception.ResourceNotFoundException;
import com.ecommerce.marketplace.inventory.model.Inventory;
import com.ecommerce.marketplace.inventory.model.InventoryEventType;
import com.ecommerce.marketplace.warehouse.model.Warehouse;
import com.ecommerce.marketplace.warehouse.model.WarehouseLocation;
import com.ecommerce.marketplace.warehouse.model.WarehouseZone;
import com.ecommerce.marketplace.warehouse.model.ZoneType;
import com.ecommerce.marketplace.warehouse.repository.WarehouseLocationRepository;
import com.ecommerce.marketplace.warehouse.repository.WarehouseRepository;
import com.ecommerce.marketplace.warehouse.repository.WarehouseZoneRepository;
import jakarta.validation.constraints.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static com.ecommerce.marketplace.wms.service.WmsInboundOps.blankToNull;

/** Zones, bins, putaway, stock by product/bin, adjustments, cycle counts and history for one warehouse. */
@Service
@RequiredArgsConstructor
public class WmsStockOps {

    private final NamedParameterJdbcTemplate sql;
    private final WmsStock stock;
    private final WarehouseRepository warehouseRepository;
    private final WarehouseZoneRepository zoneRepository;
    private final WarehouseLocationRepository locationRepository;

    private static final String CODE = "^[A-Za-z0-9-]{1,20}$";

    // ── DTOs ────────────────────────────────────────────────────────────
    public record ZoneRequest(@NotBlank @Size(max = 100) String name,
                              @NotBlank @Pattern(regexp = CODE, message = "Code: letters, numbers and dashes, max 20") String code,
                              @NotNull ZoneType zoneType) {}
    public record BinRequest(@NotNull(message = "Zone is required") UUID zoneId,
                             @NotBlank @Pattern(regexp = CODE, message = "Aisle: letters, numbers and dashes, max 20") String aisle,
                             @NotBlank @Pattern(regexp = CODE, message = "Shelf: letters, numbers and dashes, max 20") String shelf,
                             @NotBlank @Pattern(regexp = CODE, message = "Bin: letters, numbers and dashes, max 20") String bin,
                             @Pattern(regexp = "^$|^[A-Za-z0-9._/-]{3,100}$", message = "Barcode: 3-100 letters, numbers, dot, dash, slash") String barcode,
                             @Min(1) @Max(10_000_000) Integer maxWeightGrams) {}
    public record PutawayRequest(@NotNull UUID inventoryId, @NotBlank(message = "Scan the bin") @Size(max = 100) String binCode,
                                 @NotNull @Min(value = 1, message = "Quantity must be at least 1") @Max(100000) Integer qty) {}
    public record MoveRequest(@NotNull UUID inventoryId, @NotBlank @Size(max = 100) String fromBin, @NotBlank @Size(max = 100) String toBin,
                              @NotNull @Min(1) @Max(100000) Integer qty) {}
    public record AdjustRequest(@NotNull UUID inventoryId, @Size(max = 100) String binCode,
                                @NotNull InventoryEventType eventType,
                                @NotNull @Min(-100000) @Max(100000) Integer qtyChange,
                                @NotBlank(message = "A reason is required") @Size(min = 3, max = 200, message = "Reason must be 3-200 characters") String reason) {}
    public record CycleCountRequest(@NotBlank(message = "Scan the bin") @Size(max = 100) String binCode,
                                    @NotNull UUID inventoryId,
                                    @NotNull @Min(value = 0, message = "Counted quantity can't be negative") @Max(100000) Integer countedQty,
                                    @Size(max = 200) String reason) {}

    public record Zone(UUID id, String name, String code, String zoneType, boolean active, int binCount) {}
    public record Bin(UUID id, UUID zoneId, String zoneCode, String zoneType, String aisle, String shelf, String bin, String barcode,
                      boolean active, int units, int skus) {}
    public record BinContent(UUID inventoryId, String sku, String title, String sellerName, int qty) {}
    public record BinDetail(Bin bin, List<BinContent> contents) {}
    public record StockRow(UUID inventoryId, UUID variantId, String sku, String title, String sellerName,
                           int physicalQty, int reservedQty, int damagedQty, int availableQty, int safetyBuffer,
                           int binnedQty, int awaitingPutaway, String stockStatus) {}
    public record BinQty(UUID locationId, String barcode, String zoneCode, int qty) {}
    public record StockDetail(StockRow stock, List<BinQty> bins) {}
    public record LedgerRow(UUID id, String sku, String title, String eventType, int qtyChange, String referenceType, String reason, Instant createdAt) {}
    public record MovementRow(UUID id, String barcode, String sku, String movementType, int qtyChange, String reference, String reason, Instant createdAt) {}
    public record CycleCountResult(int systemQty, int countedQty, int variance) {}

    // ── Zones & bins ────────────────────────────────────────────────────
    @Transactional(readOnly = true)
    public List<Zone> zones(UUID w) {
        return sql.query("""
            SELECT z.id, z.name, z.code, z.zone_type, z.is_active, (SELECT COUNT(*) FROM warehouse_schema.warehouse_locations l WHERE l.zone_id = z.id)
            FROM warehouse_schema.warehouse_zones z WHERE z.warehouse_id = :w ORDER BY z.code
            """, new MapSqlParameterSource("w", w),
            (rs, i) -> new Zone(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getBoolean(5), rs.getInt(6)));
    }

    @Transactional
    public Zone createZone(UUID w, ZoneRequest req) {
        Warehouse warehouse = warehouseRepository.findById(w).orElseThrow(() -> new ResourceNotFoundException("Warehouse", w.toString()));
        String code = req.code().trim().toUpperCase();
        if (zoneRepository.findByWarehouseId(w).stream().anyMatch(z -> code.equalsIgnoreCase(z.getCode()))) {
            throw new BusinessRuleException("A zone with code " + code + " already exists", "DUPLICATE_ZONE");
        }
        WarehouseZone z = zoneRepository.save(WarehouseZone.builder().warehouse(warehouse).name(req.name().trim()).code(code)
            .zoneType(req.zoneType()).isActive(true).build());
        return new Zone(z.getId(), z.getName(), z.getCode(), z.getZoneType().name(), true, 0);
    }

    @Transactional(readOnly = true)
    public PageResponse<Bin> bins(UUID w, String search, UUID zoneId, int page, int size) {
        MapSqlParameterSource p = new MapSqlParameterSource("w", w).addValue("q", blankToNull(search)).addValue("z", zoneId)
            .addValue("lim", size).addValue("off", page * size);
        String where = """
            FROM warehouse_schema.warehouse_locations l JOIN warehouse_schema.warehouse_zones z ON z.id = l.zone_id
            WHERE l.warehouse_id = :w AND (CAST(:z AS uuid) IS NULL OR l.zone_id = CAST(:z AS uuid))
              AND (CAST(:q AS text) IS NULL OR UPPER(l.barcode) LIKE UPPER(CONCAT('%', CAST(:q AS text), '%')))
            """;
        Long total = sql.queryForObject("SELECT COUNT(*) " + where, p, Long.class);
        List<Bin> data = sql.query("""
            SELECT l.id, z.id, z.code, z.zone_type, l.aisle, l.shelf, l.bin, l.barcode, l.is_active,
                   COALESCE((SELECT SUM(qty) FROM warehouse_schema.bin_stock b WHERE b.location_id = l.id), 0),
                   (SELECT COUNT(*) FROM warehouse_schema.bin_stock b WHERE b.location_id = l.id AND b.qty > 0)
            """ + where + " ORDER BY l.barcode LIMIT :lim OFFSET :off", p, this::mapBin);
        long t = total == null ? 0 : total;
        return new PageResponse<>(data, t, null, (long) (page + 1) * size < t);
    }

    @Transactional
    public Bin createBin(UUID w, BinRequest req) {
        WarehouseZone zone = zoneRepository.findById(req.zoneId()).orElseThrow(() -> new ResourceNotFoundException("Zone", req.zoneId().toString()));
        if (!w.equals(zone.getWarehouse().getId())) throw new ResourceNotFoundException("Zone", req.zoneId().toString());
        String aisle = req.aisle().trim().toUpperCase(), shelf = req.shelf().trim().toUpperCase(), bin = req.bin().trim().toUpperCase();
        Integer dup = sql.queryForObject("""
            SELECT COUNT(*) FROM warehouse_schema.warehouse_locations WHERE warehouse_id = :w AND aisle = :a AND shelf = :s AND bin = :b
            """, new MapSqlParameterSource("w", w).addValue("a", aisle).addValue("s", shelf).addValue("b", bin), Integer.class);
        if (dup != null && dup > 0) throw new BusinessRuleException("That aisle/shelf/bin already exists", "DUPLICATE_BIN");
        String barcode = blankToNull(req.barcode()) != null ? req.barcode().trim().toUpperCase()
            : (zone.getWarehouse().getCode() + "-" + aisle + "-" + shelf + "-" + bin).toUpperCase();
        if (locationRepository.findByBarcode(barcode).isPresent()) {
            throw new BusinessRuleException("Barcode " + barcode + " is already in use", "DUPLICATE_BARCODE");
        }
        WarehouseLocation l = locationRepository.save(WarehouseLocation.builder().warehouse(zone.getWarehouse()).zone(zone)
            .aisle(aisle).shelf(shelf).bin(bin).barcode(barcode).maxWeightGrams(req.maxWeightGrams()).isActive(true).build());
        return new Bin(l.getId(), zone.getId(), zone.getCode(), zone.getZoneType().name(), aisle, shelf, bin, barcode, true, 0, 0);
    }

    @Transactional(readOnly = true)
    public BinDetail binByCode(UUID w, String code) {
        UUID id = stock.requireBin(w, code);
        MapSqlParameterSource p = new MapSqlParameterSource("id", id);
        Bin bin = sql.query("""
            SELECT l.id, z.id, z.code, z.zone_type, l.aisle, l.shelf, l.bin, l.barcode, l.is_active,
                   COALESCE((SELECT SUM(qty) FROM warehouse_schema.bin_stock b WHERE b.location_id = l.id), 0),
                   (SELECT COUNT(*) FROM warehouse_schema.bin_stock b WHERE b.location_id = l.id AND b.qty > 0)
            FROM warehouse_schema.warehouse_locations l JOIN warehouse_schema.warehouse_zones z ON z.id = l.zone_id WHERE l.id = :id
            """, p, this::mapBin).get(0);
        List<BinContent> contents = sql.query("""
            SELECT b.inventory_id, v.sku, pr.title, s.business_name, b.qty
            FROM warehouse_schema.bin_stock b
            JOIN inventory_schema.inventory i ON i.id = b.inventory_id
            LEFT JOIN catalog_schema.product_variants v ON v.id = i.variant_id
            LEFT JOIN catalog_schema.products pr ON pr.id = v.product_id
            LEFT JOIN seller_schema.sellers s ON s.id = i.seller_id
            WHERE b.location_id = :id AND b.qty > 0 ORDER BY v.sku
            """, p, (rs, i) -> new BinContent(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getInt(5)));
        return new BinDetail(bin, contents);
    }

    // ── Putaway ─────────────────────────────────────────────────────────
    @Transactional(readOnly = true)
    public PageResponse<StockRow> putawayQueue(UUID w, int page, int size) {
        return stockPage(w, null, "PUTAWAY", page, size);
    }

    @Transactional
    public StockDetail putaway(UUID w, UUID actor, PutawayRequest req) {
        Inventory inv = stock.requireInWarehouse(w, req.inventoryId());
        UUID bin = stock.requireBin(w, req.binCode());
        int awaiting = stock.awaitingPutaway(w, inv);
        if (req.qty() > awaiting) {
            throw new BusinessRuleException("Only " + awaiting + " unit(s) of this SKU are waiting for putaway", "PUTAWAY_EXCEEDS_STOCK");
        }
        stock.changeBin(w, bin, inv.getId(), req.qty(), "PUTAWAY", null, null, actor);
        return detail(w, inv.getId());
    }

    @Transactional
    public StockDetail move(UUID w, UUID actor, MoveRequest req) {
        Inventory inv = stock.requireInWarehouse(w, req.inventoryId());
        UUID from = stock.requireBin(w, req.fromBin());
        UUID to = stock.requireBin(w, req.toBin());
        if (from.equals(to)) throw new BusinessRuleException("Choose a different destination bin", "SAME_BIN");
        stock.changeBin(w, from, inv.getId(), -req.qty(), "MOVE_OUT", req.toBin().trim().toUpperCase(), null, actor);
        stock.changeBin(w, to, inv.getId(), req.qty(), "MOVE_IN", req.fromBin().trim().toUpperCase(), null, actor);
        return detail(w, inv.getId());
    }

    // ── Inventory ───────────────────────────────────────────────────────
    @Transactional(readOnly = true)
    public PageResponse<StockRow> stockList(UUID w, String search, String status, int page, int size) {
        return stockPage(w, blankToNull(search), blankToNull(status), page, size);
    }

    @Transactional(readOnly = true)
    public StockDetail detail(UUID w, UUID inventoryId) {
        MapSqlParameterSource p = new MapSqlParameterSource("w", w).addValue("id", inventoryId);
        List<StockRow> rows = sql.query(stockSql(" AND inv.id = :id ", ""), p, this::mapStock);
        if (rows.isEmpty()) throw new ResourceNotFoundException("Inventory", inventoryId.toString());
        List<BinQty> bins = sql.query("""
            SELECT l.id, l.barcode, z.code, b.qty FROM warehouse_schema.bin_stock b
            JOIN warehouse_schema.warehouse_locations l ON l.id = b.location_id
            JOIN warehouse_schema.warehouse_zones z ON z.id = l.zone_id
            WHERE b.inventory_id = :id AND b.warehouse_id = :w AND b.qty > 0 ORDER BY b.qty DESC
            """, p, (rs, i) -> new BinQty(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getInt(4)));
        return new StockDetail(rows.get(0), bins);
    }

    @Transactional
    public StockDetail adjust(UUID w, UUID actor, AdjustRequest req) {
        Inventory inv = stock.requireInWarehouse(w, req.inventoryId());
        int qty = req.qtyChange();
        if (qty == 0) throw new BusinessRuleException("Quantity change must not be zero", "INVALID_QUANTITY");
        switch (req.eventType()) {
            case STOCK_IN -> { if (qty < 0) throw new BusinessRuleException("Stock in must be positive", "INVALID_QUANTITY"); }
            case STOCK_OUT, DAMAGED -> { if (qty > 0) throw new BusinessRuleException(req.eventType() + " must be negative", "INVALID_QUANTITY"); }
            case ADJUSTMENT -> { }
            default -> throw new BusinessRuleException("Event type " + req.eventType() + " is system-managed", "INVALID_EVENT_TYPE");
        }
        String binCode = blankToNull(req.binCode());
        UUID bin = binCode == null ? null : stock.requireBin(w, binCode);
        if (qty < 0 && bin == null) {
            int unbinned = stock.awaitingPutaway(w, inv);
            if (unbinned < -qty) throw new BusinessRuleException("Scan the bin the units are taken from", "BIN_REQUIRED");
        }
        // one transaction: the ledger row and the bin movement commit or roll back together
        stock.changePhysical(inv, qty, req.eventType(), "WAREHOUSE_ADJUSTMENT", null, req.reason().trim(), actor);
        if (bin != null) stock.changeBin(w, bin, inv.getId(), qty, "ADJUSTMENT", null, req.reason().trim(), actor);
        return detail(w, inv.getId());
    }

    @Transactional
    public CycleCountResult cycleCount(UUID w, UUID actor, CycleCountRequest req) {
        Inventory inv = stock.requireInWarehouse(w, req.inventoryId());
        UUID bin = stock.requireBin(w, req.binCode());
        int system = stock.binQty(bin, inv.getId());
        int variance = req.countedQty() - system;
        if (variance != 0) {
            String reason = "Cycle count " + req.binCode().trim().toUpperCase() + (blankToNull(req.reason()) == null ? "" : ": " + req.reason().trim());
            stock.changePhysical(inv, variance, InventoryEventType.ADJUSTMENT, "CYCLE_COUNT", bin, reason, actor);
            stock.changeBin(w, bin, inv.getId(), variance, "CYCLE_COUNT", null, reason, actor);
        }
        return new CycleCountResult(system, req.countedQty(), variance);
    }

    @Transactional(readOnly = true)
    public PageResponse<LedgerRow> history(UUID w, UUID inventoryId, int page, int size) {
        MapSqlParameterSource p = new MapSqlParameterSource("w", w).addValue("inv", inventoryId).addValue("lim", size).addValue("off", page * size);
        String from = """
            FROM inventory_schema.inventory_ledger l
            JOIN inventory_schema.inventory i ON i.id = l.inventory_id
            LEFT JOIN catalog_schema.product_variants v ON v.id = i.variant_id
            LEFT JOIN catalog_schema.products pr ON pr.id = v.product_id
            WHERE i.warehouse_id = :w AND (CAST(:inv AS uuid) IS NULL OR i.id = CAST(:inv AS uuid))
            """;
        Long total = sql.queryForObject("SELECT COUNT(*) " + from, p, Long.class);
        List<LedgerRow> data = sql.query("SELECT l.id, v.sku, pr.title, l.event_type, l.qty_change, l.reference_type, l.reason, l.created_at "
            + from + " ORDER BY l.created_at DESC LIMIT :lim OFFSET :off", p,
            (rs, i) -> new LedgerRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getInt(5),
                rs.getString(6), rs.getString(7), rs.getTimestamp(8).toInstant()));
        long t = total == null ? 0 : total;
        return new PageResponse<>(data, t, null, (long) (page + 1) * size < t);
    }

    @Transactional(readOnly = true)
    public PageResponse<MovementRow> movements(UUID w, int page, int size) {
        MapSqlParameterSource p = new MapSqlParameterSource("w", w).addValue("lim", size).addValue("off", page * size);
        Long total = sql.queryForObject("SELECT COUNT(*) FROM warehouse_schema.bin_movements WHERE warehouse_id = :w", p, Long.class);
        List<MovementRow> data = sql.query("""
            SELECT m.id, l.barcode, v.sku, m.movement_type, m.qty_change, m.reference, m.reason, m.created_at
            FROM warehouse_schema.bin_movements m
            JOIN warehouse_schema.warehouse_locations l ON l.id = m.location_id
            JOIN inventory_schema.inventory i ON i.id = m.inventory_id
            LEFT JOIN catalog_schema.product_variants v ON v.id = i.variant_id
            WHERE m.warehouse_id = :w ORDER BY m.created_at DESC LIMIT :lim OFFSET :off
            """, p, (rs, i) -> new MovementRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getInt(5),
                rs.getString(6), rs.getString(7), rs.getTimestamp(8).toInstant()));
        long t = total == null ? 0 : total;
        return new PageResponse<>(data, t, null, (long) (page + 1) * size < t);
    }

    /** Lookup by scanned SKU within this warehouse (exact, case-insensitive). */
    @Transactional(readOnly = true)
    public List<StockRow> bySku(UUID w, String sku) {
        if (blankToNull(sku) == null) return List.of();
        return sql.query(stockSql(" AND UPPER(v.sku) = UPPER(:sku) ", ""), new MapSqlParameterSource("w", w).addValue("sku", sku.trim()), this::mapStock);
    }

    // ── helpers ─────────────────────────────────────────────────────────
    private PageResponse<StockRow> stockPage(UUID w, String search, String status, int page, int size) {
        String filter = " AND (CAST(:q AS text) IS NULL OR LOWER(v.sku) LIKE LOWER(CONCAT('%', CAST(:q AS text), '%')) OR LOWER(pr.title) LIKE LOWER(CONCAT('%', CAST(:q AS text), '%'))) ";
        String having = switch (status == null ? "" : status) {
            case "OUT_OF_STOCK" -> " WHERE x.available_qty <= 0 ";
            case "LOW_STOCK" -> " WHERE x.available_qty > 0 AND x.available_qty <= x.safety_buffer ";
            case "PUTAWAY" -> " WHERE x.awaiting > 0 ";
            default -> "";
        };
        MapSqlParameterSource p = new MapSqlParameterSource("w", w).addValue("q", search).addValue("lim", size).addValue("off", page * size);
        Long total = sql.queryForObject("SELECT COUNT(*) FROM (" + stockSql(filter, "") + ") x" + having, p, Long.class);
        List<StockRow> data = sql.query("SELECT * FROM (" + stockSql(filter, "") + ") x" + having + " ORDER BY x.sku LIMIT :lim OFFSET :off", p, this::mapStock);
        long t = total == null ? 0 : total;
        return new PageResponse<>(data, t, null, (long) (page + 1) * size < t);
    }

    private static String stockSql(String filter, String order) {
        return """
            SELECT inv.id AS inventory_id, inv.variant_id, v.sku, pr.title, s.business_name,
                   inv.physical_qty, inv.reserved_qty, inv.damaged_qty,
                   (inv.physical_qty - inv.reserved_qty - inv.damaged_qty) AS available_qty,
                   COALESCE(inv.safety_buffer, 10) AS safety_buffer,
                   COALESCE(b.q, 0) AS binned,
                   GREATEST(0, inv.physical_qty + COALESCE(c.q, 0) - COALESCE(b.q, 0)) AS awaiting
            FROM inventory_schema.inventory inv
            LEFT JOIN catalog_schema.product_variants v ON v.id = inv.variant_id
            LEFT JOIN catalog_schema.products pr ON pr.id = v.product_id
            LEFT JOIN seller_schema.sellers s ON s.id = inv.seller_id
            LEFT JOIN (SELECT inventory_id, SUM(qty) AS q FROM warehouse_schema.bin_stock GROUP BY inventory_id) b ON b.inventory_id = inv.id
            LEFT JOIN (""" + WmsStock.COMMITTED_UNPICKED + """
            ) c ON c.variant_id = inv.variant_id AND c.seller_id = inv.seller_id
            WHERE inv.warehouse_id = :w
            """ + filter + order;
    }

    private StockRow mapStock(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        int available = rs.getInt("available_qty");
        int safety = rs.getInt("safety_buffer");
        String status = available <= 0 ? "OUT_OF_STOCK" : available <= safety ? "LOW_STOCK" : "IN_STOCK";
        return new StockRow(rs.getObject("inventory_id", UUID.class), rs.getObject("variant_id", UUID.class), rs.getString("sku"),
            rs.getString("title"), rs.getString("business_name"), rs.getInt("physical_qty"), rs.getInt("reserved_qty"),
            rs.getInt("damaged_qty"), available, safety, rs.getInt("binned"), rs.getInt("awaiting"), status);
    }

    private Bin mapBin(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new Bin(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4), rs.getString(5),
            rs.getString(6), rs.getString(7), rs.getString(8), rs.getBoolean(9), rs.getInt(10), rs.getInt(11));
    }
}
