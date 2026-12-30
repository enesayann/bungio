-- Villagov V2: Worker lease locking, outbox lease partial index, and read-query indexes

ALTER TABLE payment_intents
    ADD COLUMN locked_until TIMESTAMPTZ;

CREATE INDEX idx_payment_intents_worker_lease
    ON payment_intents (status, locked_until, updated_at)
    WHERE status IN ('PENDING', 'UNKNOWN');

CREATE INDEX idx_outbox_processing_lease
    ON outbox_events (locked_until)
    WHERE status = 'PROCESSING';

CREATE INDEX idx_reservations_created_at
    ON reservations (created_at DESC);

CREATE INDEX idx_ledger_entries_created_at
    ON ledger_entries (created_at DESC);

CREATE INDEX idx_reconciliation_runs_created_at
    ON reconciliation_runs (created_at DESC);
