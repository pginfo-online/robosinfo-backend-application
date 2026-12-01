-- Seller fulfilment trail on order items (courier/tracking were previously only echoed, never stored).
ALTER TABLE order_schema.order_items ADD COLUMN IF NOT EXISTS carrier_name VARCHAR(100);
ALTER TABLE order_schema.order_items ADD COLUMN IF NOT EXISTS tracking_number VARCHAR(100);
ALTER TABLE order_schema.order_items ADD COLUMN IF NOT EXISTS tracking_url VARCHAR(500);
ALTER TABLE order_schema.order_items ADD COLUMN IF NOT EXISTS packed_at TIMESTAMPTZ;
ALTER TABLE order_schema.order_items ADD COLUMN IF NOT EXISTS shipped_at TIMESTAMPTZ;
ALTER TABLE order_schema.order_items ADD COLUMN IF NOT EXISTS cancelled_at TIMESTAMPTZ;
ALTER TABLE order_schema.order_items ADD COLUMN IF NOT EXISTS cancel_reason VARCHAR(500);

CREATE INDEX IF NOT EXISTS idx_order_items_seller_created ON order_schema.order_items (seller_id, created_at DESC);

-- In-app notification read state.
ALTER TABLE notification_schema.notification_logs ADD COLUMN IF NOT EXISTS read_at TIMESTAMPTZ;
CREATE INDEX IF NOT EXISTS idx_notification_logs_user_unread
    ON notification_schema.notification_logs (user_id) WHERE read_at IS NULL;
