-- =====================================================================
-- V7__admin_platform_enhancements.sql
-- Adds persisted platform settings, promotional banners, and
-- performance indexes for administrative queries and analytics.
-- =====================================================================

-- 1. Platform Settings (public schema)
CREATE TABLE IF NOT EXISTS public.platform_settings (
    id                              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    setting_key                     VARCHAR(50) UNIQUE NOT NULL DEFAULT 'DEFAULT',
    marketplace_name                VARCHAR(255) NOT NULL DEFAULT 'Robo Info Marketplace',
    support_email                   VARCHAR(255) DEFAULT 'support@roboinfo.in',
    support_phone                   VARCHAR(30) DEFAULT '+91-8000000000',
    default_commission_bps          INT NOT NULL DEFAULT 1000,
    default_tax_rate_percent        NUMERIC(5, 2) NOT NULL DEFAULT 18.00,
    free_shipping_threshold_paisa   BIGINT NOT NULL DEFAULT 50000,
    standard_shipping_fee_paisa     BIGINT NOT NULL DEFAULT 4900,
    default_return_window_days      INT NOT NULL DEFAULT 7,
    maintenance_mode                BOOLEAN NOT NULL DEFAULT FALSE,
    maintenance_message             TEXT,
    updated_by                      UUID,
    created_at                      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at                      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

INSERT INTO public.platform_settings (
    setting_key,
    marketplace_name,
    support_email,
    support_phone,
    default_commission_bps,
    default_tax_rate_percent,
    free_shipping_threshold_paisa,
    standard_shipping_fee_paisa,
    default_return_window_days,
    maintenance_mode
)
VALUES (
    'DEFAULT',
    'Robo Info Marketplace',
    'support@roboinfo.in',
    '+91-8000000000',
    1000,
    18.00,
    50000,
    4900,
    7,
    FALSE
)
ON CONFLICT (setting_key) DO NOTHING;

-- 2. Promotional Banners (promotion_schema)
CREATE SCHEMA IF NOT EXISTS promotion_schema;

CREATE TABLE IF NOT EXISTS promotion_schema.banners (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    title           VARCHAR(255) NOT NULL,
    subtitle        VARCHAR(500),
    image_url       VARCHAR(500) NOT NULL,
    target_url      VARCHAR(500),
    placement       VARCHAR(50) NOT NULL DEFAULT 'HOMEPAGE_HERO',
    category_id     UUID,
    display_order   INT NOT NULL DEFAULT 0,
    start_date      TIMESTAMPTZ,
    end_date        TIMESTAMPTZ,
    is_active       BOOLEAN NOT NULL DEFAULT TRUE,
    created_by      UUID,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_banners_active_placement ON promotion_schema.banners(placement, is_active, display_order);

-- 3. Performance Indexes for Admin Reporting & Queries
CREATE INDEX IF NOT EXISTS idx_users_created_at ON identity_schema.users(created_at DESC);
CREATE INDEX IF NOT EXISTS idx_users_type_status ON identity_schema.users(user_type, status);
CREATE INDEX IF NOT EXISTS idx_orders_created_at ON order_schema.orders(created_at DESC);
CREATE INDEX IF NOT EXISTS idx_orders_status_created ON order_schema.orders(status, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_payment_intents_status_created ON payment_schema.payment_intents(status, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_refunds_status_created ON payment_schema.refunds(status, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_audit_logs_created_at ON audit_schema.audit_logs(created_at DESC);
CREATE INDEX IF NOT EXISTS idx_audit_logs_action_created ON audit_schema.audit_logs(action, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_reviews_status_created ON review_schema.reviews(status, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_notification_logs_sent_at ON notification_schema.notification_logs(sent_at DESC);
