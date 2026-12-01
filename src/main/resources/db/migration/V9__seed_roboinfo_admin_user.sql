-- =====================================================================
-- V9__seed_roboinfo_admin_user.sql
-- Seed Robo Info super administrator (ROLE_ADMIN + ROLE_SUPER_ADMIN)
--   Email:    admin@roboinfo.com
--   Password: admin@123456
-- Change this password after first login in any shared/production env.
-- =====================================================================

CREATE EXTENSION IF NOT EXISTS pgcrypto;

DO $$
DECLARE
    v_admin_id UUID;
BEGIN
    INSERT INTO identity_schema.users (
        phone, email, name, user_type, status, password_hash, created_at, updated_at
    ) VALUES (
        '0000000001',
        'admin@roboinfo.com',
        'Robo Info Administrator',
        'ADMIN',
        'ACTIVE',
        crypt('admin@123456', gen_salt('bf', 12)),
        NOW(),
        NOW()
    )
    ON CONFLICT (email) DO UPDATE SET
        password_hash = EXCLUDED.password_hash,
        status = 'ACTIVE',
        user_type = 'ADMIN',
        updated_at = NOW()
    RETURNING id INTO v_admin_id;

    INSERT INTO identity_schema.user_roles (user_id, role, granted_at)
    VALUES (v_admin_id, 'ROLE_ADMIN', NOW())
    ON CONFLICT (user_id, role, resource_id) DO NOTHING;

    INSERT INTO identity_schema.user_roles (user_id, role, granted_at)
    VALUES (v_admin_id, 'ROLE_SUPER_ADMIN', NOW())
    ON CONFLICT (user_id, role, resource_id) DO NOTHING;
END $$;
