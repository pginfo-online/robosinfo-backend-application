package com.ecommerce.marketplace.wms.service;

import com.ecommerce.marketplace.common.dto.PageResponse;
import com.ecommerce.marketplace.common.exception.BusinessRuleException;
import com.ecommerce.marketplace.common.exception.ResourceNotFoundException;
import com.ecommerce.marketplace.inventory.model.Inventory;
import com.ecommerce.marketplace.inventory.model.InventoryEventType;
import com.ecommerce.marketplace.order.model.OrderItem;
import com.ecommerce.marketplace.order.repository.OrderItemRepository;
import com.ecommerce.marketplace.returns.model.ReturnDisposition;
import com.ecommerce.marketplace.returns.model.ReturnInspection;
import com.ecommerce.marketplace.returns.model.ReturnRequest;
import com.ecommerce.marketplace.returns.model.ReturnStatus;
import com.ecommerce.marketplace.returns.repository.ReturnInspectionRepository;
import com.ecommerce.marketplace.returns.repository.ReturnRequestRepository;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static com.ecommerce.marketplace.wms.service.WmsInboundOps.blankToNull;

/**
 * Returns for one warehouse: a return belongs to the warehouse that fulfilled its order item.
 * Receive (-> RECEIVED_AT_WAREHOUSE), then QC pass/fail; a pass with RESTOCK_AS_NEW puts the units back into stock.
 * Refunds and replacements stay with the marketplace finance flow.
 */
@Service
@RequiredArgsConstructor
public class WmsReturnOps {

    /** Return statuses in which the parcel is on its way to the warehouse. */
    static final Set<ReturnStatus> INBOUND = Set.of(ReturnStatus.APPROVED, ReturnStatus.PICKUP_SCHEDULED, ReturnStatus.PICKED_UP, ReturnStatus.IN_TRANSIT);

    private final NamedParameterJdbcTemplate sql;
    private final ReturnRequestRepository returnRepository;
    private final ReturnInspectionRepository inspectionRepository;
    private final OrderItemRepository orderItemRepository;
    private final WmsStock stock;

    public record QcRequest(@NotNull(message = "Choose pass or fail") Boolean passed,
                            ReturnDisposition disposition,
                            @Size(max = 100) String binCode,
                            @Size(max = 1000) String notes,
                            @Size(max = 1000) String defectDescription) {}

    public record ReturnRow(UUID id, String returnNumber, String status, String reason, String returnType, String orderNumber,
                            String sku, String title, int qty, String sellerName, String customerNotes, Instant createdAt,
                            Boolean qcPassed, String disposition, String inspectorNotes, Instant inspectedAt) {}

    private static final String FROM = """
        FROM order_schema.return_requests r
        JOIN order_schema.order_items oi ON oi.id = r.order_item_id
        JOIN order_schema.orders o ON o.id = oi.order_id
        LEFT JOIN catalog_schema.product_variants v ON v.id = r.variant_id
        LEFT JOIN catalog_schema.products pr ON pr.id = v.product_id
        LEFT JOIN seller_schema.sellers s ON s.id = r.seller_id
        LEFT JOIN order_schema.return_inspections ri ON ri.return_request_id = r.id
        WHERE oi.fulfillment_warehouse_id = :w
        """;
    private static final String COLS = """
        SELECT r.id, r.return_number, r.status, r.reason, r.return_type, o.order_number, v.sku, pr.title, oi.qty, s.business_name,
               r.customer_notes, r.created_at, ri.qc_passed, ri.disposition, ri.inspector_notes, ri.inspected_at
        """;

    @Transactional(readOnly = true)
    public PageResponse<ReturnRow> list(UUID w, String view, int page, int size) {
        String filter = switch (view == null ? "" : view) {
            case "INBOUND" -> " AND r.status IN ('APPROVED','PICKUP_SCHEDULED','PICKED_UP','IN_TRANSIT') ";
            case "AWAITING_QC" -> " AND r.status = 'RECEIVED_AT_WAREHOUSE' ";
            case "DONE" -> " AND r.status IN ('QC_PASSED','QC_FAILED','REFUNDED','REPLACED') ";
            default -> " AND r.status IN ('APPROVED','PICKUP_SCHEDULED','PICKED_UP','IN_TRANSIT','RECEIVED_AT_WAREHOUSE','QC_PASSED','QC_FAILED','REFUNDED','REPLACED') ";
        };
        MapSqlParameterSource p = new MapSqlParameterSource("w", w).addValue("lim", size).addValue("off", page * size);
        Long total = sql.queryForObject("SELECT COUNT(*) " + FROM + filter, p, Long.class);
        List<ReturnRow> data = sql.query(COLS + FROM + filter + " ORDER BY r.created_at DESC LIMIT :lim OFFSET :off", p, this::map);
        long t = total == null ? 0 : total;
        return new PageResponse<>(data, t, null, (long) (page + 1) * size < t);
    }

    @Transactional(readOnly = true)
    public ReturnRow get(UUID w, UUID id) {
        List<ReturnRow> rows = sql.query(COLS + FROM + " AND r.id = :id", new MapSqlParameterSource("w", w).addValue("id", id), this::map);
        if (rows.isEmpty()) throw new ResourceNotFoundException("Return", id.toString());
        return rows.get(0);
    }

    /** Looks up a return by its number (scan the label) within this warehouse. */
    @Transactional(readOnly = true)
    public ReturnRow byNumber(UUID w, String number) {
        List<ReturnRow> rows = sql.query(COLS + FROM + " AND UPPER(r.return_number) = UPPER(:n)",
            new MapSqlParameterSource("w", w).addValue("n", number == null ? "" : number.trim()), this::map);
        if (rows.isEmpty()) throw new ResourceNotFoundException("Return", number);
        return rows.get(0);
    }

    @Transactional
    public ReturnRow receive(UUID w, UUID id) {
        ReturnRequest r = owned(w, id);
        if (!INBOUND.contains(r.getStatus())) {
            throw new BusinessRuleException("A return in status " + r.getStatus() + " can't be received", "INVALID_RETURN_TRANSITION");
        }
        r.setStatus(ReturnStatus.RECEIVED_AT_WAREHOUSE);
        returnRepository.saveAndFlush(r);
        return get(w, id);
    }

    @Transactional
    public ReturnRow qc(UUID w, UUID staffId, UUID id, QcRequest req) {
        ReturnRequest r = owned(w, id);
        if (r.getStatus() != ReturnStatus.RECEIVED_AT_WAREHOUSE) {
            throw new BusinessRuleException("Receive the return before QC", "INVALID_RETURN_TRANSITION");
        }
        if (inspectionRepository.findByReturnRequestId(r.getId()).isPresent()) {
            throw new BusinessRuleException("This return was already inspected", "ALREADY_INSPECTED");
        }
        boolean passed = req.passed();
        ReturnDisposition disposition = req.disposition() != null ? req.disposition()
            : passed ? ReturnDisposition.RESTOCK_AS_NEW : ReturnDisposition.SCRAP;
        if (!passed && disposition != ReturnDisposition.SCRAP) {
            throw new BusinessRuleException("Failed items can only be scrapped", "INVALID_DISPOSITION");
        }
        if (!passed && blankToNull(req.defectDescription()) == null) {
            throw new BusinessRuleException("Describe the defect for a failed QC", "DEFECT_REQUIRED");
        }
        OrderItem item = orderItemRepository.findById(r.getOrderItemId())
            .orElseThrow(() -> new ResourceNotFoundException("Order item", r.getOrderItemId().toString()));
        if (passed && disposition == ReturnDisposition.RESTOCK_AS_NEW) {
            UUID bin = stock.requireBin(w, req.binCode());
            Inventory inv = stock.resolveForWarehouse(w, r.getVariantId(), r.getSellerId());
            stock.changePhysical(inv, item.getQty(), InventoryEventType.STOCK_IN, "RETURN", r.getId(), "Restocked from return " + r.getReturnNumber(), staffId);
            stock.changeBin(w, bin, inv.getId(), item.getQty(), "RESTOCK", r.getReturnNumber(), null, staffId);
        }
        inspectionRepository.saveAndFlush(ReturnInspection.builder().returnRequest(r).warehouseId(w).inspectedBy(staffId).qcPassed(passed)
            .disposition(disposition).inspectorNotes(blankToNull(req.notes())).defectDescription(blankToNull(req.defectDescription()))
            .inspectedAt(Instant.now()).build());
        r.setStatus(passed ? ReturnStatus.QC_PASSED : ReturnStatus.QC_FAILED);
        returnRepository.saveAndFlush(r);
        return get(w, id);
    }

    private ReturnRequest owned(UUID w, UUID id) {
        ReturnRequest r = returnRepository.findById(id).orElseThrow(() -> new ResourceNotFoundException("Return", id.toString()));
        UUID wh = orderItemRepository.findById(r.getOrderItemId()).map(OrderItem::getFulfillmentWarehouseId).orElse(null);
        if (!w.equals(wh)) throw new ResourceNotFoundException("Return", id.toString());
        return r;
    }

    private ReturnRow map(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        Object qc = rs.getObject(13);
        return new ReturnRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6),
            rs.getString(7), rs.getString(8), rs.getInt(9), rs.getString(10), rs.getString(11),
            rs.getTimestamp(12) == null ? null : rs.getTimestamp(12).toInstant(), qc == null ? null : (Boolean) qc,
            rs.getString(14), rs.getString(15), rs.getTimestamp(16) == null ? null : rs.getTimestamp(16).toInstant());
    }
}
