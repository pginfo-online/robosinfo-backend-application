-- Seller onboarding review trail: why an application was rejected and when it was (re)submitted.
ALTER TABLE seller_schema.sellers ADD COLUMN IF NOT EXISTS rejection_reason TEXT;
ALTER TABLE seller_schema.sellers ADD COLUMN IF NOT EXISTS submitted_at TIMESTAMPTZ;
ALTER TABLE seller_schema.sellers ADD COLUMN IF NOT EXISTS reviewed_at TIMESTAMPTZ;

-- Existing rejected sellers: keep onboarding status consistent with seller status.
UPDATE seller_schema.sellers SET onboarding_status = 'REJECTED' WHERE status = 'REJECTED' AND onboarding_status <> 'REJECTED';
