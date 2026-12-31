-- Villagov V10: Scope provider_tx_id uniqueness per tenant and store unreferenced
-- reconciliation fallback matches separately from exact reference matches.

-- 1. Drop global unique constraint on provider_tx_id and replace with per-tenant partial unique index
ALTER TABLE payment_intents
    DROP CONSTRAINT IF EXISTS payment_intents_provider_tx_id_key;

CREATE UNIQUE INDEX uq_payment_intents_tenant_provider_tx
    ON payment_intents (tenant_id, provider_tx_id)
    WHERE provider_tx_id IS NOT NULL;

-- 2. Track unreferenced manual bank fallback matches separately on reconciliation_runs
ALTER TABLE reconciliation_runs
    ADD COLUMN fallback_matched_count INT NOT NULL DEFAULT 0,
    ADD COLUMN fallback_matches JSONB NOT NULL DEFAULT '[]'::jsonb;
