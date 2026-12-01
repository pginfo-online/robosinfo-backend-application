-- =====================================================================
-- V8__fix_platform_settings_version_column.sql
-- Adds the optimistic-locking `version` column to platform_settings.
-- Hibernate BaseEntity requires this column to be NOT NULL BIGINT.
-- We backfill existing rows to 0 before adding the NOT NULL constraint.
-- =====================================================================

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = 'public'
          AND table_name   = 'platform_settings'
          AND column_name  = 'version'
    ) THEN
        -- Add as nullable first, backfill, then add constraint
        ALTER TABLE public.platform_settings ADD COLUMN version BIGINT DEFAULT 0;
        UPDATE public.platform_settings SET version = 0 WHERE version IS NULL;
        ALTER TABLE public.platform_settings ALTER COLUMN version SET NOT NULL;
        RAISE NOTICE 'platform_settings.version column added and backfilled.';
    ELSE
        -- Column already exists; ensure no NULLs remain
        UPDATE public.platform_settings SET version = 0 WHERE version IS NULL;
        RAISE NOTICE 'platform_settings.version column already exists; NULLs backfilled.';
    END IF;
END $$;
