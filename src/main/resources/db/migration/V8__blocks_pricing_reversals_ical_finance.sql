-- Villagov V8: Property Blocks, Dynamic Pricing (Weekend + Overrides), Payment Reversals,
-- Housekeeping Status, iCal (.ics) Sync Feeds, and Expense Tracking.

-- 1. Property columns: weekend rate, housekeeping status, iCal export token
ALTER TABLE properties
    ADD COLUMN weekend_rate_try NUMERIC(12, 2) CHECK (weekend_rate_try IS NULL OR weekend_rate_try > 0),
    ADD COLUMN housekeeping_status VARCHAR(24) NOT NULL DEFAULT 'READY'
        CHECK (housekeeping_status IN ('READY', 'NEEDS_CLEANING', 'IN_PROGRESS')),
    ADD COLUMN housekeeping_updated_at TIMESTAMPTZ,
    ADD COLUMN ical_token VARCHAR(64)
        DEFAULT (md5(clock_timestamp()::text || random()::text) || substr(md5(gen_random_uuid()::text), 1, 16));

UPDATE properties
   SET ical_token = md5(id::text || clock_timestamp()::text || random()::text)
                    || substr(md5(gen_random_uuid()::text), 1, 16)
 WHERE ical_token IS NULL;

ALTER TABLE properties
    ALTER COLUMN ical_token SET NOT NULL,
    ADD CONSTRAINT uq_properties_ical_token UNIQUE (ical_token);

-- 2. iCal external feeds (created before property_blocks so blocks can reference feed_id)
CREATE TABLE property_ical_feeds (
    id              UUID         PRIMARY KEY,
    tenant_id       UUID         NOT NULL REFERENCES tenants(id),
    property_id     UUID         NOT NULL REFERENCES properties(id) ON DELETE CASCADE,
    name            VARCHAR(80)  NOT NULL,
    feed_url        TEXT         NOT NULL,
    last_synced_at  TIMESTAMPTZ,
    last_status     VARCHAR(24)  NOT NULL DEFAULT 'PENDING'
        CHECK (last_status IN ('PENDING', 'OK', 'ERROR')),
    last_error      VARCHAR(255),
    imported_count  INT          NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX idx_property_ical_feeds_tenant_prop
    ON property_ical_feeds (tenant_id, property_id);

-- 3. Property maintenance / personal use / external iCal blocks
CREATE TABLE property_blocks (
    id            UUID         PRIMARY KEY,
    tenant_id     UUID         NOT NULL REFERENCES tenants(id),
    property_id   UUID         NOT NULL REFERENCES properties(id) ON DELETE CASCADE,
    block_period  DATERANGE    NOT NULL CHECK (lower_inc(block_period) AND NOT upper_inc(block_period) AND NOT isempty(block_period)),
    reason        VARCHAR(160) NOT NULL DEFAULT 'Bakim / Kisisel Kullanim',
    source        VARCHAR(24)  NOT NULL DEFAULT 'MANUAL' CHECK (source IN ('MANUAL', 'ICAL')),
    feed_id       UUID         REFERENCES property_ical_feeds(id) ON DELETE CASCADE,
    external_uid  VARCHAR(255),
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_property_blocks_no_overlap
        EXCLUDE USING gist (
            property_id WITH =,
            block_period WITH &&
        )
);

CREATE INDEX idx_property_blocks_tenant_prop
    ON property_blocks (tenant_id, property_id);

CREATE INDEX idx_property_blocks_feed
    ON property_blocks (feed_id)
    WHERE feed_id IS NOT NULL;

-- 4. Property custom date-range price overrides (holidays, peak seasons)
CREATE TABLE property_price_overrides (
    id                UUID           PRIMARY KEY,
    tenant_id         UUID           NOT NULL REFERENCES tenants(id),
    property_id       UUID           NOT NULL REFERENCES properties(id) ON DELETE CASCADE,
    price_period      DATERANGE      NOT NULL CHECK (lower_inc(price_period) AND NOT upper_inc(price_period) AND NOT isempty(price_period)),
    nightly_rate_try  NUMERIC(12, 2) NOT NULL CHECK (nightly_rate_try > 0),
    label             VARCHAR(80)    NOT NULL DEFAULT 'Ozel Fiyat',
    created_at        TIMESTAMPTZ    NOT NULL DEFAULT now(),
    CONSTRAINT uq_property_price_override_no_overlap
        EXCLUDE USING gist (
            property_id WITH =,
            price_period WITH &&
        )
);

CREATE INDEX idx_property_price_overrides_prop
    ON property_price_overrides (tenant_id, property_id);

-- 5. Payment reversals (append-only correction for mistaken manual payment entries)
ALTER TABLE payment_intents
    DROP CONSTRAINT IF EXISTS chk_payment_intents_kind;

ALTER TABLE payment_intents
    ADD CONSTRAINT chk_payment_intents_kind
        CHECK (kind IN ('PAYMENT', 'DEPOSIT', 'REMAINDER', 'REFUND', 'REVERSAL'));

ALTER TABLE payment_intents
    ADD COLUMN reversed_intent_id UUID UNIQUE REFERENCES payment_intents(id);

DROP INDEX IF EXISTS uq_payment_intents_one_in_flight_payment;

CREATE UNIQUE INDEX uq_payment_intents_one_in_flight_payment
    ON payment_intents (reservation_id)
    WHERE kind NOT IN ('REFUND', 'REVERSAL') AND status IN ('PENDING', 'UNKNOWN');

-- 6. Monthly operating expenses for Kasa / Finance screen
CREATE TABLE expenses (
    id            UUID           PRIMARY KEY,
    tenant_id     UUID           NOT NULL REFERENCES tenants(id),
    business_id   UUID           NOT NULL REFERENCES businesses(id),
    property_id   UUID           REFERENCES properties(id) ON DELETE SET NULL,
    expense_date  DATE           NOT NULL,
    category      VARCHAR(32)    NOT NULL CHECK (category IN ('CLEANING', 'UTILITIES', 'MAINTENANCE', 'SUPPLIES', 'OTHER')),
    amount_try    NUMERIC(12, 2) NOT NULL CHECK (amount_try > 0),
    description   VARCHAR(200)   NOT NULL,
    created_at    TIMESTAMPTZ    NOT NULL DEFAULT now()
);

CREATE INDEX idx_expenses_tenant_date
    ON expenses (tenant_id, expense_date DESC);
