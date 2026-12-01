package com.ecommerce.marketplace.wms.service;

import com.ecommerce.marketplace.catalog.model.ProductVariant;
import com.ecommerce.marketplace.catalog.repository.ProductVariantRepository;
import com.ecommerce.marketplace.catalog.repository.SellerListingRepository;
import com.ecommerce.marketplace.common.dto.PageResponse;
import com.ecommerce.marketplace.common.exception.BusinessRuleException;
import com.ecommerce.marketplace.common.exception.ResourceNotFoundException;
import com.ecommerce.marketplace.inventory.model.Inventory;
import com.ecommerce.marketplace.inventory.model.InventoryEventType;
import com.ecommerce.marketplace.seller.model.SellerStatus;
import com.ecommerce.marketplace.seller.repository.SellerRepository;
import com.ecommerce.marketplace.warehouse.model.*;
import com.ecommerce.marketplace.warehouse.repository.GoodsReceiptNoteRepository;
import com.ecommerce.marketplace.warehouse.repository.WarehouseRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

/** Inbound: expected receipts (GRN status EXPECTED), receiving with damage, completion into stock, discrepancies. */
@Service
@RequiredArgsConstructor
public class WmsInboundOps {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private final GoodsReceiptNoteRepository grnRepository;
    private final WarehouseRepository warehouseRepository;
    private final SellerRepository sellerRepository;
    private final ProductVariantRepository variantRepository;
    private final SellerListingRepository listingRepository;
    private final NamedParameterJdbcTemplate sql;
    private final WmsStock stock;
    private final com.ecommerce.marketplace.notification.service.NotificationHub notificationHub;
    private final com.ecommerce.marketplace.inventory.repository.InventoryRepository inventoryRepository;

    // ── DTOs ────────────────────────────────────────────────────────────
    public record ExpectedLine(@NotBlank(message = "SKU is required") @Size(max = 100) String sku,
                               @NotNull @Min(value = 1, message = "Expected quantity must be at least 1") @Max(100000) Integer expectedQty) {}
    public record CreateExpectedRequest(@NotNull(message = "Seller is required") UUID sellerId,
                                        @Size(max = 100, message = "Reference must be at most 100 characters") String consignmentReference,
                                        @Size(max = 1000) String notes,
                                        @NotEmpty(message = "Add at least one SKU") @Size(max = 200) List<@Valid ExpectedLine> items) {}
    public record ReceiveLine(@NotNull UUID itemId,
                              @NotNull @Min(0) @Max(100000) Integer receivedQty,
                              @NotNull @Min(0) @Max(100000) Integer damagedQty,
                              @Size(max = 500) String notes) {}
    public record ReceiveRequest(@NotEmpty @Size(max = 200) List<@Valid ReceiveLine> items, boolean complete,
                                 Boolean moveSellerStock) {}

    public record GrnLine(UUID id, UUID variantId, String sku, String title, int expectedQty, int receivedQty,
                          int damagedQty, int acceptedQty, int discrepancy, String disposition, String notes) {}
    public record Grn(UUID id, String grnNumber, String status, UUID sellerId, String sellerName, String consignmentReference,
                      String notes, Instant receivedAt, Instant createdAt, int totalExpected, int totalReceived, int totalDamaged,
                      boolean hasDiscrepancy, List<GrnLine> items) {}
    public record SellerOption(UUID id, String businessName) {}
    public record SellerSendRequest(@NotNull(message = "Choose the SKU") UUID variantId,
                                    @NotNull(message = "Enter the quantity") @Min(value = 1, message = "Send at least 1 unit")
                                    @Max(value = 100000, message = "At most 100000 units") Integer qty,
                                    @Size(max = 100, message = "Reference must be at most 100 characters") String reference,
                                    @Size(max = 1000, message = "Notes must be at most 1000 characters") String notes) {}
    public record SellerSendResult(String grnNumber, String warehouseName, String warehouseCity, int qty) {}
    public record Discrepancy(UUID grnId, String grnNumber, String sellerName, String sku, String title,
                              int expectedQty, int receivedQty, int damagedQty, Instant receivedAt) {}

    // ── Reads ───────────────────────────────────────────────────────────
    @Transactional(readOnly = true)
    public List<SellerOption> sellers(String search) {
        return sql.query("""
            SELECT id, business_name FROM seller_schema.sellers
            WHERE status = 'VERIFIED' AND (CAST(:q AS text) IS NULL OR LOWER(business_name) LIKE LOWER(CONCAT('%', CAST(:q AS text), '%')))
            ORDER BY business_name LIMIT 20
            """, new MapSqlParameterSource("q", blankToNull(search)),
            (rs, i) -> new SellerOption(rs.getObject(1, UUID.class), rs.getString(2)));
    }

    @Transactional(readOnly = true)
    public PageResponse<Grn> list(UUID w, String status, int page, int size) {
        MapSqlParameterSource p = new MapSqlParameterSource("w", w).addValue("s", blankToNull(status))
            .addValue("lim", size).addValue("off", page * size);
        String where = " WHERE g.warehouse_id = :w AND (CAST(:s AS text) IS NULL OR g.status = CAST(:s AS text)) ";
        Long total = sql.queryForObject("SELECT COUNT(*) FROM warehouse_schema.goods_receipt_notes g" + where, p, Long.class);
        List<UUID> ids = sql.queryForList("SELECT g.id FROM warehouse_schema.goods_receipt_notes g" + where
            + " ORDER BY CASE g.status WHEN 'EXPECTED' THEN 0 WHEN 'RECEIVED' THEN 1 ELSE 2 END, g.created_at DESC LIMIT :lim OFFSET :off", p, UUID.class);
        List<Grn> data = new ArrayList<>();
        for (UUID id : ids) data.add(load(w, id));
        long t = total == null ? 0 : total;
        return new PageResponse<>(data, t, null, (long) (page + 1) * size < t);
    }

    @Transactional(readOnly = true)
    public Grn get(UUID w, UUID id) {
        return load(w, id);
    }

    @Transactional(readOnly = true)
    public PageResponse<Discrepancy> discrepancies(UUID w, int page, int size) {
        MapSqlParameterSource p = new MapSqlParameterSource("w", w).addValue("lim", size).addValue("off", page * size);
        String from = """
            FROM warehouse_schema.goods_receipt_items gi
            JOIN warehouse_schema.goods_receipt_notes g ON g.id = gi.grn_id
            LEFT JOIN seller_schema.sellers s ON s.id = g.seller_id
            LEFT JOIN catalog_schema.product_variants v ON v.id = gi.variant_id
            LEFT JOIN catalog_schema.products pr ON pr.id = v.product_id
            WHERE g.warehouse_id = :w AND g.status = 'COMPLETED' AND (gi.received_qty <> gi.expected_qty OR gi.damaged_qty > 0)
            """;
        Long total = sql.queryForObject("SELECT COUNT(*) " + from, p, Long.class);
        List<Discrepancy> data = sql.query("""
            SELECT g.id, g.grn_number, s.business_name, v.sku, pr.title, gi.expected_qty, gi.received_qty, gi.damaged_qty, g.received_at
            """ + from + " ORDER BY g.received_at DESC LIMIT :lim OFFSET :off", p,
            (rs, i) -> new Discrepancy(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                rs.getInt(6), rs.getInt(7), rs.getInt(8), rs.getTimestamp(9) == null ? null : rs.getTimestamp(9).toInstant()));
        long t = total == null ? 0 : total;
        return new PageResponse<>(data, t, null, (long) (page + 1) * size < t);
    }

    // ── Writes ──────────────────────────────────────────────────────────
    /**
     * Seller panel: announce units being sent to the warehouse that already holds this SKU. Creates an EXPECTED receipt
     * there (same as staff creating one); stock changes only when staff receive and complete it.
     */
    @Transactional
    public SellerSendResult sellerSendsStock(UUID sellerId, UUID userId, SellerSendRequest req) {
        var inv = inventoryRepository.findByVariantIdAndSellerId(req.variantId(), sellerId)
            .filter(i -> i.getWarehouseId() != null && !WmsStock.SELLER_HELD.equals(i.getWarehouseId()))
            .orElseThrow(() -> new BusinessRuleException(
                "This SKU isn't stocked in a marketplace warehouse. Use Add stock to record units you hold yourself.", "NOT_WAREHOUSE_STOCK"));
        Warehouse warehouse = warehouseRepository.findById(inv.getWarehouseId())
            .orElseThrow(() -> new ResourceNotFoundException("Warehouse", inv.getWarehouseId().toString()));
        String sku = variantRepository.findById(req.variantId())
            .orElseThrow(() -> new ResourceNotFoundException("SKU", req.variantId().toString())).getSku();
        String ref = trimOrNull(req.reference());
        Grn grn = createExpected(warehouse.getId(), userId, new CreateExpectedRequest(sellerId,
            ref == null ? "Sent by seller" : ref, req.notes(), List.of(new ExpectedLine(sku, req.qty()))));
        notificationHub.notifyWarehouseStaff(warehouse.getId(), "Stock on the way: " + grn.grnNumber(),
            req.qty() + " unit(s) of " + sku + " sent by a seller" + (ref == null ? "" : " (" + ref + ")") + ". Receive it in Inbound when it arrives.");
        return new SellerSendResult(grn.grnNumber(), warehouse.getName(), warehouse.getCity(), req.qty());
    }

    @Transactional
    public Grn createExpected(UUID w, UUID staffId, CreateExpectedRequest req) {
        var seller = sellerRepository.findById(req.sellerId())
            .orElseThrow(() -> new ResourceNotFoundException("Seller", req.sellerId().toString()));
        if (seller.getStatus() != SellerStatus.VERIFIED) {
            throw new BusinessRuleException("Only verified sellers can send stock", "SELLER_NOT_VERIFIED");
        }
        Warehouse warehouse = warehouseRepository.findById(w).orElseThrow(() -> new ResourceNotFoundException("Warehouse", w.toString()));
        Map<UUID, Integer> qtyByVariant = new LinkedHashMap<>();
        for (ExpectedLine line : req.items()) {
            ProductVariant v = variantRepository.findBySku(line.sku().trim()).or(() -> variantRepository.findFirstBySkuIgnoreCase(line.sku().trim()))
                .orElseThrow(() -> new ResourceNotFoundException("SKU", line.sku().trim()));
            if (listingRepository.findBySellerIdAndVariantId(seller.getId(), v.getId()).isEmpty()) {
                throw new BusinessRuleException("SKU " + line.sku().trim() + " isn't listed by this seller", "SKU_NOT_LISTED");
            }
            qtyByVariant.merge(v.getId(), line.expectedQty(), Integer::sum);
        }
        GoodsReceiptNote grn = GoodsReceiptNote.builder()
            .grnNumber(number("GRN")).warehouse(warehouse).sellerId(seller.getId()).status(GrnStatus.EXPECTED)
            .consignmentReference(trimOrNull(req.consignmentReference())).receivedBy(staffId).notes(trimOrNull(req.notes()))
            .build();
        for (var e : qtyByVariant.entrySet()) {
            grn.getItems().add(GoodsReceiptItem.builder().grn(grn).variantId(e.getKey()).expectedQty(e.getValue())
                .receivedQty(0).passedQty(0).failedQty(0).damagedQty(0).disposition(ItemDisposition.ACCEPTED).build());
        }
        grn = grnRepository.saveAndFlush(grn);
        return load(w, grn.getId());
    }

    @Transactional
    public Grn receive(UUID w, UUID staffId, UUID grnId, ReceiveRequest req) {
        GoodsReceiptNote grn = owned(w, grnId);
        if (grn.getStatus() != GrnStatus.EXPECTED && grn.getStatus() != GrnStatus.RECEIVED) {
            throw new BusinessRuleException("This receipt is already " + grn.getStatus(), "GRN_NOT_OPEN");
        }
        Map<UUID, GoodsReceiptItem> items = new HashMap<>();
        grn.getItems().forEach(i -> items.put(i.getId(), i));
        for (ReceiveLine line : req.items()) {
            GoodsReceiptItem item = items.get(line.itemId());
            if (item == null) throw new ResourceNotFoundException("Receipt line", line.itemId().toString());
            if (line.damagedQty() > line.receivedQty()) {
                throw new BusinessRuleException("Damaged units can't exceed received units", "INVALID_QUANTITY");
            }
            int accepted = line.receivedQty() - line.damagedQty();
            item.setReceivedQty(line.receivedQty());
            item.setDamagedQty(line.damagedQty());
            item.setPassedQty(accepted);
            item.setFailedQty(line.damagedQty());
            item.setDisposition(accepted > 0 ? ItemDisposition.ACCEPTED : line.receivedQty() > 0 ? ItemDisposition.REJECTED : ItemDisposition.ACCEPTED);
            item.setNotes(trimOrNull(line.notes()));
        }
        grn.setStatus(GrnStatus.RECEIVED);
        grn.setReceivedBy(staffId);
        grn.setReceivedAt(Instant.now());
        if (req.complete()) {
            if (grn.getItems().stream().allMatch(i -> i.getReceivedQty() == 0)) {
                throw new BusinessRuleException("Nothing was received. Cancel the receipt instead.", "NOTHING_RECEIVED");
            }
            for (GoodsReceiptItem item : grn.getItems()) {
                if (item.getPassedQty() <= 0) continue;
                Inventory inv = stock.resolveForWarehouse(w, item.getVariantId(), grn.getSellerId(),
                    Boolean.TRUE.equals(req.moveSellerStock()), "GRN", grn.getId(), staffId);
                stock.changePhysical(inv, item.getPassedQty(), InventoryEventType.STOCK_IN, "GRN", grn.getId(),
                    "Received on " + grn.getGrnNumber(), staffId);
            }
            grn.setStatus(GrnStatus.COMPLETED);
        }
        grnRepository.saveAndFlush(grn);
        return load(w, grnId);
    }

    @Transactional
    public Grn cancel(UUID w, UUID grnId) {
        GoodsReceiptNote grn = owned(w, grnId);
        if (grn.getStatus() != GrnStatus.EXPECTED) {
            throw new BusinessRuleException("Only expected receipts that haven't been received can be cancelled", "GRN_NOT_CANCELLABLE");
        }
        grn.setStatus(GrnStatus.REJECTED);
        grnRepository.saveAndFlush(grn);
        return load(w, grnId);
    }

    // ── helpers ─────────────────────────────────────────────────────────
    private GoodsReceiptNote owned(UUID w, UUID grnId) {
        GoodsReceiptNote grn = grnRepository.findById(grnId).orElseThrow(() -> new ResourceNotFoundException("Receipt", grnId.toString()));
        if (!w.equals(grn.getWarehouse().getId())) throw new ResourceNotFoundException("Receipt", grnId.toString());
        return grn;
    }

    private Grn load(UUID w, UUID id) {
        MapSqlParameterSource p = new MapSqlParameterSource("w", w).addValue("id", id);
        List<Grn> head = sql.query("""
            SELECT g.id, g.grn_number, g.status, g.seller_id, s.business_name, g.consignment_reference, g.notes, g.received_at, g.created_at
            FROM warehouse_schema.goods_receipt_notes g LEFT JOIN seller_schema.sellers s ON s.id = g.seller_id
            WHERE g.id = :id AND g.warehouse_id = :w
            """, p, (rs, i) -> new Grn(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getObject(4, UUID.class),
                rs.getString(5), rs.getString(6), rs.getString(7),
                rs.getTimestamp(8) == null ? null : rs.getTimestamp(8).toInstant(),
                rs.getTimestamp(9) == null ? null : rs.getTimestamp(9).toInstant(), 0, 0, 0, false, List.of()));
        if (head.isEmpty()) throw new ResourceNotFoundException("Receipt", id.toString());
        Grn g = head.get(0);
        boolean done = "COMPLETED".equals(g.status());
        List<GrnLine> lines = sql.query("""
            SELECT gi.id, gi.variant_id, v.sku, pr.title, gi.expected_qty, gi.received_qty, gi.damaged_qty, gi.passed_qty, gi.disposition, gi.notes
            FROM warehouse_schema.goods_receipt_items gi
            LEFT JOIN catalog_schema.product_variants v ON v.id = gi.variant_id
            LEFT JOIN catalog_schema.products pr ON pr.id = v.product_id
            WHERE gi.grn_id = :id ORDER BY v.sku
            """, p, (rs, i) -> new GrnLine(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4),
                rs.getInt(5), rs.getInt(6), rs.getInt(7), rs.getInt(8), rs.getInt(6) - rs.getInt(5), rs.getString(9), rs.getString(10)));
        int exp = lines.stream().mapToInt(GrnLine::expectedQty).sum();
        int rec = lines.stream().mapToInt(GrnLine::receivedQty).sum();
        int dmg = lines.stream().mapToInt(GrnLine::damagedQty).sum();
        boolean disc = done && lines.stream().anyMatch(l -> l.discrepancy() != 0 || l.damagedQty() > 0);
        return new Grn(g.id(), g.grnNumber(), g.status(), g.sellerId(), g.sellerName(), g.consignmentReference(), g.notes(),
            g.receivedAt(), g.createdAt(), exp, rec, dmg, disc, lines);
    }

    public static String number(String prefix) {
        return prefix + "-" + LocalDate.now(IST).format(DateTimeFormatter.BASIC_ISO_DATE) + "-" + ThreadLocalRandom.current().nextInt(100000, 999999);
    }

    static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    static String trimOrNull(String s) {
        return blankToNull(s);
    }
}
