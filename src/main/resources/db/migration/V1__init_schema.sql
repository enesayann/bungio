-- Villagov Initial Schema (PostgreSQL 16)
-- Enforces engine-level non-overlapping reservations, append-only double-entry ledger,
-- idempotency keys, transactional outbox, and end-of-day bank reconciliation.

CREATE EXTENSION IF NOT EXISTS btree_gist;

-- 1. Properties (Sapanca Villas & Bungalows)
CREATE TABLE properties (
    id                UUID PRIMARY KEY,
    code              VARCHAR(32)    NOT NULL UNIQUE,
    name              VARCHAR(120)   NOT NULL,
    district          VARCHAR(64)    NOT NULL,
    max_guests        SMALLINT       NOT NULL CHECK (max_guests > 0),
    nightly_rate_try  NUMERIC(12, 2) NOT NULL CHECK (nightly_rate_try > 0),
    deposit_ratio     NUMERIC(4, 2)  NOT NULL DEFAULT 0.30 CHECK (deposit_ratio > 0 AND deposit_ratio <= 1.00),
    active            BOOLEAN        NOT NULL DEFAULT TRUE,
    created_at        TIMESTAMPTZ    NOT NULL DEFAULT now()
);

-- 2. Reservations with GiST Partial Exclusion Constraint
CREATE TABLE reservations (
    id                      UUID PRIMARY KEY,
    property_id             UUID           NOT NULL REFERENCES properties(id),
    guest_name              VARCHAR(120)   NOT NULL,
    guest_phone             VARCHAR(32)    NOT NULL,
    channel                 VARCHAR(24)    NOT NULL CHECK (channel IN ('WHATSAPP', 'INSTAGRAM', 'WEB', 'PHONE', 'AGENCY')),
    agency_commission_ratio NUMERIC(4, 2)  NOT NULL DEFAULT 0.00 CHECK (agency_commission_ratio >= 0 AND agency_commission_ratio <= 0.50),
    stay_period             DATERANGE      NOT NULL CHECK (lower_inc(stay_period) AND NOT upper_inc(stay_period) AND NOT isempty(stay_period)),
    status                  VARCHAR(24)    NOT NULL CHECK (status IN ('HOLD', 'CONFIRMED', 'PAID_IN_FULL', 'EXPIRED', 'CANCELLED')),
    total_amount_try        NUMERIC(12, 2) NOT NULL CHECK (total_amount_try > 0),
    deposit_amount_try      NUMERIC(12, 2) NOT NULL CHECK (deposit_amount_try > 0 AND deposit_amount_try <= total_amount_try),
    hold_expires_at         TIMESTAMPTZ,
    version                 BIGINT         NOT NULL DEFAULT 0,
    created_at              TIMESTAMPTZ    NOT NULL DEFAULT now(),
    updated_at              TIMESTAMPTZ    NOT NULL DEFAULT now(),
    CONSTRAINT uq_reservations_no_overlap
        EXCLUDE USING gist (
            property_id WITH =,
            stay_period WITH &&
        )
        WHERE (status IN ('HOLD', 'CONFIRMED', 'PAID_IN_FULL'))
);

CREATE INDEX idx_reservations_expiring_holds
    ON reservations (hold_expires_at)
    WHERE status = 'HOLD';

CREATE INDEX idx_reservations_property_active_period
    ON reservations USING gist (property_id, stay_period)
    WHERE status IN ('HOLD', 'CONFIRMED', 'PAID_IN_FULL');

-- 3. Idempotency Keys (Stripe-style IN_PROGRESS + COMPLETED)
CREATE TABLE idempotency_keys (
    id              UUID PRIMARY KEY,
    scope           VARCHAR(64)  NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    request_hash    CHAR(64)     NOT NULL,
    status          VARCHAR(16)  NOT NULL CHECK (status IN ('IN_PROGRESS', 'COMPLETED')),
    http_status     SMALLINT,
    response_body   JSONB,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    expires_at      TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uq_idempotency_scope_key UNIQUE (scope, idempotency_key)
);

CREATE INDEX idx_idempotency_expires_at ON idempotency_keys (expires_at);

-- 4. Payment Intents (DEPOSIT, REMAINDER, REFUND)
CREATE TABLE payment_intents (
    id              UUID PRIMARY KEY,
    reservation_id  UUID           NOT NULL REFERENCES reservations(id),
    kind            VARCHAR(24)    NOT NULL CHECK (kind IN ('DEPOSIT', 'REMAINDER', 'REFUND')),
    amount_try      NUMERIC(12, 2) NOT NULL CHECK (amount_try > 0),
    method          VARCHAR(16)    NOT NULL CHECK (method IN ('IBAN', 'POS', 'CASH')),
    provider_tx_id  VARCHAR(64)    UNIQUE,
    status          VARCHAR(16)    NOT NULL CHECK (status IN ('PENDING', 'UNKNOWN', 'SUCCEEDED', 'FAILED')),
    failure_reason  VARCHAR(255),
    settled_at      TIMESTAMPTZ,
    version         BIGINT         NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ    NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ    NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX uq_payment_intents_active_deposit
    ON payment_intents (reservation_id)
    WHERE kind = 'DEPOSIT' AND status IN ('PENDING', 'UNKNOWN', 'SUCCEEDED');

CREATE UNIQUE INDEX uq_payment_intents_active_remainder
    ON payment_intents (reservation_id)
    WHERE kind = 'REMAINDER' AND status IN ('PENDING', 'UNKNOWN', 'SUCCEEDED');

CREATE INDEX idx_payment_intents_settled_bank
    ON payment_intents (settled_at)
    WHERE status = 'SUCCEEDED' AND method IN ('IBAN', 'POS');

CREATE INDEX idx_payment_intents_pending_unknown
    ON payment_intents (status, updated_at)
    WHERE status IN ('PENDING', 'UNKNOWN');

CREATE INDEX idx_payment_intents_reservation
    ON payment_intents (reservation_id);

-- 5. Append-Only Double-Entry Ledger
CREATE TABLE ledger_accounts (
    id           UUID PRIMARY KEY,
    code         VARCHAR(40)  NOT NULL UNIQUE,
    name         VARCHAR(120) NOT NULL,
    account_type VARCHAR(24)  NOT NULL CHECK (account_type IN ('ASSET', 'LIABILITY', 'REVENUE', 'EXPENSE')),
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE ledger_entries (
    id             UUID PRIMARY KEY,
    reference_type VARCHAR(40)  NOT NULL,
    reference_id   UUID         NOT NULL,
    description    VARCHAR(255) NOT NULL,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_ledger_entries_ref UNIQUE (reference_type, reference_id)
);

CREATE TABLE ledger_lines (
    id         UUID PRIMARY KEY,
    entry_id   UUID           NOT NULL REFERENCES ledger_entries(id),
    account_id UUID           NOT NULL REFERENCES ledger_accounts(id),
    debit_try  NUMERIC(12, 2) NOT NULL DEFAULT 0.00 CHECK (debit_try >= 0),
    credit_try NUMERIC(12, 2) NOT NULL DEFAULT 0.00 CHECK (credit_try >= 0),
    CHECK ((debit_try > 0 AND credit_try = 0) OR (credit_try > 0 AND debit_try = 0))
);

CREATE INDEX idx_ledger_lines_entry ON ledger_lines (entry_id);
CREATE INDEX idx_ledger_lines_account ON ledger_lines (account_id);

-- Immutability triggers on ledger tables
CREATE OR REPLACE FUNCTION fn_prevent_ledger_mutation() RETURNS TRIGGER AS $$
BEGIN
    RAISE EXCEPTION 'Ledger tables are append-only; % on % is prohibited', TG_OP, TG_TABLE_NAME
        USING ERRCODE = '55000';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_ledger_entries_immutable
    BEFORE UPDATE OR DELETE ON ledger_entries
    FOR EACH ROW EXECUTE FUNCTION fn_prevent_ledger_mutation();

CREATE TRIGGER trg_ledger_lines_immutable
    BEFORE UPDATE OR DELETE ON ledger_lines
    FOR EACH ROW EXECUTE FUNCTION fn_prevent_ledger_mutation();

-- Deferred balance constraint trigger: every committed ledger_entry must have SUM(debit) == SUM(credit) > 0
CREATE OR REPLACE FUNCTION fn_enforce_ledger_entry_balanced() RETURNS TRIGGER AS $$
DECLARE
    v_debit    NUMERIC(14, 2);
    v_credit   NUMERIC(14, 2);
    v_count    INT;
BEGIN
    SELECT COUNT(*), COALESCE(SUM(debit_try), 0), COALESCE(SUM(credit_try), 0)
      INTO v_count, v_debit, v_credit
      FROM ledger_lines
     WHERE entry_id = NEW.id;

    IF v_count < 2 OR v_debit <= 0 OR v_debit <> v_credit THEN
        RAISE EXCEPTION 'Unbalanced ledger entry %: lines=%, debit=%, credit=%',
            NEW.id, v_count, v_debit, v_credit
            USING ERRCODE = '23514';
    END IF;
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;

CREATE OR REPLACE FUNCTION fn_enforce_ledger_line_entry_balanced() RETURNS TRIGGER AS $$
DECLARE
    v_debit    NUMERIC(14, 2);
    v_credit   NUMERIC(14, 2);
    v_count    INT;
BEGIN
    SELECT COUNT(*), COALESCE(SUM(debit_try), 0), COALESCE(SUM(credit_try), 0)
      INTO v_count, v_debit, v_credit
      FROM ledger_lines
     WHERE entry_id = NEW.entry_id;

    IF v_count < 2 OR v_debit <= 0 OR v_debit <> v_credit THEN
        RAISE EXCEPTION 'Unbalanced ledger entry % after line insert: lines=%, debit=%, credit=%',
            NEW.entry_id, v_count, v_debit, v_credit
            USING ERRCODE = '23514';
    END IF;
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;

CREATE CONSTRAINT TRIGGER trg_ledger_entries_balanced
    AFTER INSERT ON ledger_entries
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION fn_enforce_ledger_entry_balanced();

CREATE CONSTRAINT TRIGGER trg_ledger_lines_balanced
    AFTER INSERT ON ledger_lines
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION fn_enforce_ledger_line_entry_balanced();

-- Seed active chart of accounts (no unused accounts)
INSERT INTO ledger_accounts (id, code, name, account_type) VALUES
    ('10000000-0000-0000-0000-000000000001', 'BANK_CLEARING',     'Banka ve POS Tahsilat Hesabi', 'ASSET'),
    ('10000000-0000-0000-0000-000000000002', 'CASH_ON_HAND',      'Kasa Nakit Hesabi',            'ASSET'),
    ('20000000-0000-0000-0000-000000000001', 'DEPOSIT_LIABILITY', 'Alinan Kapora Yukumlulugu',    'LIABILITY'),
    ('20000000-0000-0000-0000-000000000002', 'AGENCY_PAYABLE',    'Acente Komisyon Borclari',     'LIABILITY'),
    ('40000000-0000-0000-0000-000000000001', 'BOOKING_REVENUE',   'Konaklama ve Iptal Gelirleri', 'REVENUE'),
    ('50000000-0000-0000-0000-000000000001', 'AGENCY_COMMISSION', 'Acente Komisyon Giderleri',    'EXPENSE');

-- 6. Transactional Outbox Events
CREATE TABLE outbox_events (
    id              UUID PRIMARY KEY,
    aggregate_type  VARCHAR(48)  NOT NULL,
    aggregate_id    UUID         NOT NULL,
    event_type      VARCHAR(64)  NOT NULL,
    payload         JSONB        NOT NULL,
    status          VARCHAR(16)  NOT NULL CHECK (status IN ('PENDING', 'PROCESSING', 'SENT', 'DEAD_LETTER')),
    attempts        SMALLINT     NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    locked_until    TIMESTAMPTZ,
    last_error      VARCHAR(512),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX idx_outbox_pending_due
    ON outbox_events (next_attempt_at)
    WHERE status IN ('PENDING', 'PROCESSING');

-- 7. End-of-Day Bank Reconciliation
CREATE TABLE reconciliation_runs (
    id                   UUID PRIMARY KEY,
    business_date        DATE        NOT NULL,
    source_file_hash     CHAR(64)    NOT NULL UNIQUE,
    total_bank_records   INT         NOT NULL,
    total_ledger_records INT         NOT NULL,
    matched_count        INT         NOT NULL,
    mismatch_count       INT         NOT NULL,
    duration_ms          BIGINT      NOT NULL,
    created_at           TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE reconciliation_mismatches (
    id                UUID PRIMARY KEY,
    run_id            UUID           NOT NULL REFERENCES reconciliation_runs(id),
    mismatch_type     VARCHAR(32)    NOT NULL CHECK (mismatch_type IN (
        'MISSING_IN_LEDGER', 'MISSING_IN_BANK', 'AMOUNT_MISMATCH', 'DIRECTION_MISMATCH', 'DUPLICATE_BANK_TX'
    )),
    provider_tx_id    VARCHAR(64),
    payment_intent_id UUID,
    bank_amount_try   NUMERIC(12, 2),
    ledger_amount_try NUMERIC(12, 2),
    details           JSONB          NOT NULL
);

CREATE INDEX idx_reconciliation_mismatches_run ON reconciliation_mismatches (run_id);
