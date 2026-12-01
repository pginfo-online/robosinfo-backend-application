package com.ecommerce.marketplace.wms.service;

import com.ecommerce.marketplace.common.exception.BusinessRuleException;
import com.ecommerce.marketplace.common.exception.ResourceNotFoundException;
import com.ecommerce.marketplace.inventory.model.Inventory;
import com.ecommerce.marketplace.inventory.model.InventoryEventType;
import com.ecommerce.marketplace.inventory.model.InventoryLedger;
import com.ecommerce.marketplace.inventory.repository.InventoryLedgerRepository;
import com.ecommerce.marketplace.inventory.repository.InventoryRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/**
 * Shared stock engine for the warehouse panel. Inventory rows stay one per (variant, seller), with
 * {@code warehouse_id} saying where the units are; bins hold the physical units inside a warehouse.
 * Every quantity change writes an immutable ledger row (inventory) and/or movement row (bins).
 * Callers must run inside a transaction.
 */
@Component
@RequiredArgsConstructor
public class WmsStock {

    /** Order items whose units are sold (physical already decremented at payment) but not yet picked off a shelf. */
    static final String COMMITTED_UNPICKED = """
        SELECT oi.variant_id, oi.seller_id, SUM(oi.qty - COALESCE(p.picked, 0)) AS q
        FROM order_schema.order_items oi
        JOIN order_schema.orders o ON o.id = oi.order_id
        LEFT JOIN (SELECT order_item_id, SUM(qty_picked) AS picked FROM warehouse_schema.picklist_items GROUP BY order_item_id) p
               ON p.order_item_id = oi.id
        WHERE oi.fulfillment_warehouse_id = :w
          AND oi.status IN ('CREATED','CONFIRMED','PROCESSING')
          AND o.status IN ('PAID','PROCESSING')
        GROUP BY oi.variant_id, oi.seller_id
        """;

    private final JdbcTemplate jdbc;
    private final InventoryRepository inventoryRepository;
    private final InventoryLedgerRepository ledgerRepository;

    /** The seller's own (self-shipped) stock location; not a marketplace warehouse. */
    static final UUID SELLER_HELD = UUID.fromString("00000000-0000-0000-0000-000000000001");

    /** The (variant, seller) inventory row placed in warehouse {@code w}, creating or relocating an empty row. */
    public Inventory resolveForWarehouse(UUID w, UUID variantId, UUID sellerId) {
        return resolveForWarehouse(w, variantId, sellerId, false, null, null, null);
    }

    /**
     * Like {@link #resolveForWarehouse(UUID, UUID, UUID)}, but a row holding the seller's own (self-shipped) stock can be
     * moved to warehouse fulfilment when {@code moveSellerStock} is set: the seller-held count is written off in the
     * ledger (the warehouse count becomes the truth) and the row moves to {@code w}. Refused while units are reserved.
     */
    public Inventory resolveForWarehouse(UUID w, UUID variantId, UUID sellerId, boolean moveSellerStock,
                                         String refType, UUID refId, UUID actor) {
        Inventory inv = inventoryRepository.findByVariantIdAndSellerIdForUpdate(variantId, sellerId).orElse(null);
        if (inv == null) {
            return inventoryRepository.saveAndFlush(Inventory.builder()
                .variantId(variantId).sellerId(sellerId).warehouseId(w)
                .physicalQty(0).reservedQty(0).damagedQty(0).build());
        }
        if (w.equals(inv.getWarehouseId())) return inv;
        boolean empty = inv.getPhysicalQty() == 0 && inv.getReservedQty() == 0 && inv.getDamagedQty() == 0 && binnedTotal(inv.getId()) == 0;
        boolean sellerHeld = inv.getWarehouseId() == null || SELLER_HELD.equals(inv.getWarehouseId())
            || !isWarehouse(inv.getWarehouseId());
        if (!empty && sellerHeld) {
            if (inv.getReservedQty() > 0) {
                throw new BusinessRuleException("The seller has " + inv.getReservedQty()
                    + " unit(s) of this SKU reserved for open orders they ship themselves. Complete the receipt after those orders ship.",
                    "SELLER_STOCK_RESERVED");
            }
            if (!moveSellerStock) {
                throw new BusinessRuleException("The seller ships this SKU from their own stock (" + inv.getPhysicalQty()
                    + " unit(s)). Completing will move it to warehouse fulfilment: only the units received here will be sellable.",
                    "SELLER_HELD_STOCK");
            }
            int held = inv.getPhysicalQty();
            inv.setPhysicalQty(0);
            inv.setDamagedQty(0);
            inv.setWarehouseId(w);
            inventoryRepository.saveAndFlush(inv);
            ledgerRepository.save(InventoryLedger.builder()
                .inventoryId(inv.getId()).eventType(InventoryEventType.STOCK_OUT).qtyChange(-held)
                .referenceType(refType).referenceId(refId)
                .reason("Moved to warehouse fulfilment; seller-held units are no longer sellable").actorId(actor).build());
            return inv;
        }
        if (!empty) {
            throw new BusinessRuleException(
                "This seller's stock for the SKU is held at another location. Multi-location stock isn't supported yet.",
                "STOCK_HELD_ELSEWHERE");
        }
        inv.setWarehouseId(w);
        return inventoryRepository.saveAndFlush(inv);
    }

    /** Locks an inventory row that must belong to warehouse {@code w}; 404 otherwise. */
    public Inventory requireInWarehouse(UUID w, UUID inventoryId) {
        Inventory inv = inventoryRepository.findByIdForUpdate(inventoryId)
            .orElseThrow(() -> new ResourceNotFoundException("Inventory", inventoryId.toString()));
        if (!w.equals(inv.getWarehouseId())) throw new ResourceNotFoundException("Inventory", inventoryId.toString());
        return inv;
    }

    public void changePhysical(Inventory inv, int delta, InventoryEventType type, String refType, UUID refId, String reason, UUID actor) {
        if (delta == 0) return;
        int next = inv.getPhysicalQty() + delta;
        if (next < 0 || next < inv.getReservedQty() + inv.getDamagedQty()) {
            throw new BusinessRuleException("Not enough free stock for this change (reserved units can't be removed)", "STOCK_UNDERFLOW");
        }
        inv.setPhysicalQty(next);
        inventoryRepository.saveAndFlush(inv);
        ledgerRepository.save(InventoryLedger.builder()
            .inventoryId(inv.getId()).eventType(type).qtyChange(delta)
            .referenceType(refType).referenceId(refId).reason(reason).actorId(actor).build());
    }

    /** Active bin of warehouse {@code w} by barcode (case-insensitive); 404 otherwise. */
    public UUID requireBin(UUID w, String code) {
        if (code == null || code.isBlank()) throw new BusinessRuleException("Scan or enter a bin", "BIN_REQUIRED");
        List<UUID> ids = jdbc.queryForList("""
                SELECT id FROM warehouse_schema.warehouse_locations
                WHERE warehouse_id = ? AND UPPER(barcode) = UPPER(?) AND is_active = TRUE
                """, UUID.class, w, code.trim());
        if (ids.isEmpty()) throw new ResourceNotFoundException("Bin", code.trim());
        return ids.get(0);
    }

    /** Verifies a location id belongs to warehouse {@code w}. */
    public void requireLocation(UUID w, UUID locationId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM warehouse_schema.warehouse_locations WHERE id = ? AND warehouse_id = ?",
            Integer.class, locationId, w);
        if (n == null || n == 0) throw new ResourceNotFoundException("Bin", locationId.toString());
    }

    public int binQty(UUID locationId, UUID inventoryId) {
        Integer q = jdbc.queryForObject("SELECT COALESCE(SUM(qty),0) FROM warehouse_schema.bin_stock WHERE location_id = ? AND inventory_id = ?",
            Integer.class, locationId, inventoryId);
        return q == null ? 0 : q;
    }

    private boolean isWarehouse(UUID id) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM warehouse_schema.warehouses WHERE id = ?", Integer.class, id);
        return n != null && n > 0;
    }

    public int binnedTotal(UUID inventoryId) {
        Integer q = jdbc.queryForObject("SELECT COALESCE(SUM(qty),0) FROM warehouse_schema.bin_stock WHERE inventory_id = ?", Integer.class, inventoryId);
        return q == null ? 0 : q;
    }

    public int committedUnpicked(UUID w, Inventory inv) {
        List<Integer> q = jdbc.queryForList("""
            SELECT COALESCE(SUM(oi.qty - COALESCE(p.picked, 0)), 0)
            FROM order_schema.order_items oi
            JOIN order_schema.orders o ON o.id = oi.order_id
            LEFT JOIN (SELECT order_item_id, SUM(qty_picked) AS picked FROM warehouse_schema.picklist_items GROUP BY order_item_id) p
                   ON p.order_item_id = oi.id
            WHERE oi.fulfillment_warehouse_id = ? AND oi.variant_id = ? AND oi.seller_id = ?
              AND oi.status IN ('CREATED','CONFIRMED','PROCESSING') AND o.status IN ('PAID','PROCESSING')
            """, Integer.class, w, inv.getVariantId(), inv.getSellerId());
        return q.isEmpty() || q.get(0) == null ? 0 : Math.max(0, q.get(0));
    }

    /** Units in the building that aren't on a shelf yet. */
    public int awaitingPutaway(UUID w, Inventory inv) {
        return Math.max(0, inv.getPhysicalQty() + committedUnpicked(w, inv) - binnedTotal(inv.getId()));
    }

    /** Applies a bin delta (never below zero) and records the movement. */
    public void changeBin(UUID w, UUID locationId, UUID inventoryId, int delta, String type, String reference, String reason, UUID actor) {
        if (delta == 0) return;
        if (delta > 0) {
            jdbc.update("""
                INSERT INTO warehouse_schema.bin_stock (warehouse_id, location_id, inventory_id, qty) VALUES (?, ?, ?, ?)
                ON CONFLICT (location_id, inventory_id) DO UPDATE SET qty = warehouse_schema.bin_stock.qty + EXCLUDED.qty, updated_at = NOW()
                """, w, locationId, inventoryId, delta);
        } else {
            int n = jdbc.update("""
                UPDATE warehouse_schema.bin_stock SET qty = qty + ?, updated_at = NOW()
                WHERE location_id = ? AND inventory_id = ? AND qty + ? >= 0
                """, delta, locationId, inventoryId, delta);
            if (n == 0) throw new BusinessRuleException("The bin doesn't hold enough units of this SKU", "BIN_STOCK_SHORT");
            jdbc.update("DELETE FROM warehouse_schema.bin_stock WHERE location_id = ? AND inventory_id = ? AND qty = 0", locationId, inventoryId);
        }
        jdbc.update("""
            INSERT INTO warehouse_schema.bin_movements (warehouse_id, location_id, inventory_id, movement_type, qty_change, reference, reason, actor_id)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            """, w, locationId, inventoryId, type, delta, reference, reason, actor);
    }

    /** The bin in warehouse {@code w} holding the most units of an inventory row, if any. */
    public UUID bestBin(UUID inventoryId) {
        List<UUID> ids = jdbc.queryForList(
            "SELECT location_id FROM warehouse_schema.bin_stock WHERE inventory_id = ? AND qty > 0 ORDER BY qty DESC LIMIT 1",
            UUID.class, inventoryId);
        return ids.isEmpty() ? null : ids.get(0);
    }
}
