package com.ecommerce.marketplace.wms.service;

import com.ecommerce.marketplace.delivery.model.Shipment;
import com.ecommerce.marketplace.delivery.model.ShipmentItem;
import com.ecommerce.marketplace.delivery.model.ShipmentStatus;
import com.ecommerce.marketplace.delivery.repository.ShipmentRepository;
import com.ecommerce.marketplace.order.model.Order;
import com.ecommerce.marketplace.order.model.OrderItem;
import com.ecommerce.marketplace.order.repository.OrderItemRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * Creates the warehouse shipments for paid order items that a marketplace warehouse fulfils.
 * Called when payment succeeds (OrderService.updateOrderStatus -> PAID); a startup backfill covers paid orders
 * that predate this. Idempotent: an order item that already has a shipment item is never shipped twice.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WarehouseShipmentService implements ApplicationRunner {

    private static final String PENDING = """
        SELECT oi.id, oi.order_id, oi.seller_id, oi.fulfillment_warehouse_id
        FROM order_schema.order_items oi
        JOIN order_schema.orders o ON o.id = oi.order_id
        WHERE oi.fulfillment_warehouse_id IS NOT NULL
          AND o.status IN ('PAID','PROCESSING') AND oi.status IN ('CREATED','CONFIRMED')
          AND NOT EXISTS (SELECT 1 FROM shipping_schema.shipment_items si WHERE si.order_item_id = oi.id)
        """;

    private final NamedParameterJdbcTemplate sql;
    private final ShipmentRepository shipmentRepository;
    private final OrderItemRepository orderItemRepository;
    private final com.ecommerce.marketplace.notification.service.NotificationHub notificationHub;

    @Value("${app.wms.backfill-shipments:true}")
    private boolean backfillOnStartup;

    /** Shipments for one paid order: one per (warehouse, seller). Returns how many were created. */
    @Transactional
    public int createForOrder(UUID orderId) {
        // serialize concurrent payment confirmations (verify + webhook) for the same order
        sql.query("SELECT id FROM order_schema.orders WHERE id = :id FOR UPDATE", new MapSqlParameterSource("id", orderId), rs -> { });
        return create(sql.query(PENDING + " AND oi.order_id = :id", new MapSqlParameterSource("id", orderId), this::row));
    }

    /** All paid orders whose warehouse items have no shipment yet. */
    @Transactional
    public int backfill() {
        return create(sql.query(PENDING, new MapSqlParameterSource(), this::row));
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!backfillOnStartup) return;
        try {
            int n = backfill();
            if (n > 0) log.info("Backfilled {} warehouse shipment(s) for paid orders", n);
        } catch (Exception e) {
            log.warn("Warehouse shipment backfill skipped: {}", e.getMessage());
        }
    }

    private int create(List<UUID[]> rows) {
        Map<String, List<UUID>> groups = new LinkedHashMap<>();
        Map<String, UUID> warehouseOf = new HashMap<>();
        for (UUID[] r : rows) {
            String key = r[1] + "|" + r[2] + "|" + r[3];
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(r[0]);
            warehouseOf.put(key, r[3]);
        }
        for (var e : groups.entrySet()) {
            List<OrderItem> items = orderItemRepository.findAllById(e.getValue());
            Order order = items.get(0).getOrder();
            Shipment s = Shipment.builder().orderId(order.getId()).sellerId(items.get(0).getSellerId()).warehouseId(warehouseOf.get(e.getKey()))
                .awbNumber(WmsInboundOps.number("AWB")).status(ShipmentStatus.CREATED).carrierName("INTERNAL_FLEET")
                .shippingAddressSnapshot(order.getShippingAddressSnapshot()).isCod(false).codAmountPaisa(0L).build();
            for (OrderItem oi : items) {
                s.getItems().add(ShipmentItem.builder().shipment(s).orderItemId(oi.getId()).variantId(oi.getVariantId()).qty(oi.getQty()).build());
            }
            shipmentRepository.saveAndFlush(s);
            int units = items.stream().mapToInt(OrderItem::getQty).sum();
            notificationHub.notifyWarehouseStaff(s.getWarehouseId(), "New order to pick: " + order.getOrderNumber(),
                units + " unit(s) · AWB " + s.getAwbNumber() + ". Open Outbound to add it to a pick list.");
        }
        return groups.size();
    }

    private UUID[] row(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new UUID[]{rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class), rs.getObject(4, UUID.class)};
    }
}
