-- Villagov V9: Persist iCal skipped conflict counts and link new ledger entries to reservations
-- so repeated revenue recognition / reversal cycles on PAID_IN_FULL reschedules stay exact.
-- NOTE: No UPDATE backfill is executed on ledger_entries because ledger tables are strictly
-- append-only (fn_prevent_ledger_mutation trigger). Historical rows continue to resolve via
-- reference_id matching in LedgerService.hasRevenueRecognized.

-- 1. Persist skipped_conflicts count on external iCal feeds
ALTER TABLE property_ical_feeds
    ADD COLUMN skipped_conflicts INT NOT NULL DEFAULT 0;

-- 2. Link new ledger_entries directly to reservations on INSERT
ALTER TABLE ledger_entries
    ADD COLUMN reservation_id UUID REFERENCES reservations(id);

CREATE INDEX idx_ledger_entries_tenant_res_ref
    ON ledger_entries (tenant_id, reservation_id, reference_type)
    WHERE reservation_id IS NOT NULL;
