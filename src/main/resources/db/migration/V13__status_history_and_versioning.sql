-- Role-based status control: one audit row per status change, and optimistic locking on the rows that change
-- (orders and shipments already have `version` from V1; order_items gets one here. IF NOT EXISTS keeps all three safe).

CREATE TABLE IF NOT EXISTS order_schema.status_history (
    id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_type      VARCHAR(20)  NOT NULL,            -- ORDER | ORDER_ITEM | SHIPMENT
    entity_id        UUID         NOT NULL,
    order_id         UUID         NOT NULL,
    from_status      VARCHAR(30),
    to_status        VARCHAR(30)  NOT NULL,
    actor_id         UUID,                             -- null for system actions (payment webhook)
    actor_role       VARCHAR(30)  NOT NULL,            -- CUSTOMER | SELLER | WAREHOUSE_STAFF | DELIVERY_PARTNER | ADMIN | SYSTEM
    reason           VARCHAR(500),
    carrier_name     VARCHAR(100),
    tracking_number  VARCHAR(100),
    tracking_url     VARCHAR(500),
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_status_history_order ON order_schema.status_history (order_id, created_at);
CREATE INDEX IF NOT EXISTS idx_status_history_entity ON order_schema.status_history (entity_id, created_at);

ALTER TABLE order_schema.orders       ADD COLUMN IF NOT EXISTS version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE order_schema.order_items  ADD COLUMN IF NOT EXISTS version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE shipping_schema.shipments ADD COLUMN IF NOT EXISTS version BIGINT NOT NULL DEFAULT 0;
