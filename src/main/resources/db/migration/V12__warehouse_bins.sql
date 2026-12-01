-- Warehouse panel: bin-level stock, bin movement history, fulfilment indexes.

-- Staff -> warehouse scoping uses the existing identity_schema.user_roles.resource_type/resource_id
-- columns on the ROLE_WAREHOUSE_STAFF row (resource_type = 'WAREHOUSE'). The panel never takes a
-- warehouse id from the client.
CREATE INDEX IF NOT EXISTS idx_user_roles_resource ON identity_schema.user_roles(resource_type, resource_id);

-- Units of an inventory row sitting in a bin. Sum over bins <= units physically in the building.
CREATE TABLE IF NOT EXISTS warehouse_schema.bin_stock (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    warehouse_id    UUID NOT NULL REFERENCES warehouse_schema.warehouses(id) ON DELETE CASCADE,
    location_id     UUID NOT NULL REFERENCES warehouse_schema.warehouse_locations(id) ON DELETE CASCADE,
    inventory_id    UUID NOT NULL REFERENCES inventory_schema.inventory(id) ON DELETE CASCADE,
    qty             INT NOT NULL DEFAULT 0 CHECK (qty >= 0),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (location_id, inventory_id)
);
CREATE INDEX IF NOT EXISTS idx_bin_stock_inventory ON warehouse_schema.bin_stock(inventory_id);
CREATE INDEX IF NOT EXISTS idx_bin_stock_warehouse ON warehouse_schema.bin_stock(warehouse_id);

-- Immutable log of every bin quantity change (putaway, pick, adjustment, cycle count, restock, move).
CREATE TABLE IF NOT EXISTS warehouse_schema.bin_movements (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    warehouse_id    UUID NOT NULL REFERENCES warehouse_schema.warehouses(id) ON DELETE CASCADE,
    location_id     UUID NOT NULL REFERENCES warehouse_schema.warehouse_locations(id) ON DELETE CASCADE,
    inventory_id    UUID NOT NULL REFERENCES inventory_schema.inventory(id) ON DELETE CASCADE,
    movement_type   VARCHAR(30) NOT NULL,
    qty_change      INT NOT NULL,
    reference       VARCHAR(100),
    reason          VARCHAR(255),
    actor_id        UUID,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_bin_movements_wh_created ON warehouse_schema.bin_movements(warehouse_id, created_at DESC);

-- Fulfilment lookups by warehouse.
CREATE INDEX IF NOT EXISTS idx_order_items_fulfillment_wh ON order_schema.order_items(fulfillment_warehouse_id);
CREATE INDEX IF NOT EXISTS idx_shipments_warehouse ON shipping_schema.shipments(warehouse_id, status);
CREATE INDEX IF NOT EXISTS idx_inventory_warehouse ON inventory_schema.inventory(warehouse_id);
CREATE INDEX IF NOT EXISTS idx_grn_wh_status ON warehouse_schema.goods_receipt_notes(warehouse_id, status);
