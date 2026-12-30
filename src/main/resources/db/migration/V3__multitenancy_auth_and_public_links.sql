-- Villagov V3: Multi-Tenant Isolation, Operator/Owner Auth, Public Share Tokens, and Operational Fields

-- 1. Tenants (Villa & Bungalow Operators)
CREATE TABLE tenants (
    id              UUID PRIMARY KEY,
    name            VARCHAR(160) NOT NULL,
    slug            VARCHAR(100) NOT NULL UNIQUE,
    whatsapp_phone  VARCHAR(32),
    iban_info       VARCHAR(120),
    account_holder  VARCHAR(160),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- Seed system default tenant strictly for migration backfill
INSERT INTO tenants (id, name, slug, whatsapp_phone)
VALUES ('00000000-0000-0000-0000-000000000001', 'Varsayilan Isletme', 'default-tenant', '+905550000000');

-- 2. Users (OPERATOR and read-only property OWNER)
CREATE TABLE users (
    id             UUID PRIMARY KEY,
    tenant_id      UUID         NOT NULL REFERENCES tenants(id),
    email          VARCHAR(255) NOT NULL UNIQUE,
    password_hash  VARCHAR(255) NOT NULL,
    full_name      VARCHAR(160) NOT NULL,
    role           VARCHAR(16)  NOT NULL CHECK (role IN ('OPERATOR', 'OWNER')),
    active         BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX idx_users_tenant_role ON users (tenant_id, role);

-- 3. Properties: add tenant_id, public slug, description, cover_image_url
ALTER TABLE properties
    ADD COLUMN tenant_id UUID NOT NULL DEFAULT '00000000-0000-0000-0000-000000000001' REFERENCES tenants(id),
    ADD COLUMN slug VARCHAR(120),
    ADD COLUMN description TEXT,
    ADD COLUMN cover_image_url TEXT;

UPDATE properties
   SET slug = lower(regexp_replace(code, '[^a-zA-Z0-9]+', '-', 'g')) || '-' || substr(id::text, 1, 6)
 WHERE slug IS NULL;

ALTER TABLE properties
    ALTER COLUMN tenant_id DROP DEFAULT,
    ALTER COLUMN slug SET NOT NULL,
    DROP CONSTRAINT properties_code_key,
    ADD CONSTRAINT uq_properties_slug UNIQUE (slug),
    ADD CONSTRAINT uq_properties_tenant_code UNIQUE (tenant_id, code);

CREATE INDEX idx_properties_tenant ON properties (tenant_id, created_at DESC);

-- 4. Owner -> Property Read-Only Access Mapping
CREATE TABLE owner_property_access (
    owner_user_id  UUID        NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    property_id    UUID        NOT NULL REFERENCES properties(id) ON DELETE CASCADE,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (owner_user_id, property_id)
);

CREATE INDEX idx_owner_access_property ON owner_property_access (property_id);

-- 5. Reservations: add tenant_id, unpredictable public_token, and operational notes
ALTER TABLE reservations
    ADD COLUMN tenant_id UUID NOT NULL DEFAULT '00000000-0000-0000-0000-000000000001' REFERENCES tenants(id),
    ADD COLUMN public_token VARCHAR(64),
    ADD COLUMN notes VARCHAR(500);

UPDATE reservations
   SET public_token = md5(id::text || clock_timestamp()::text || random()::text)
                   || substr(md5(gen_random_uuid()::text), 1, 16)
 WHERE public_token IS NULL;

ALTER TABLE reservations
    ALTER COLUMN tenant_id DROP DEFAULT,
    ALTER COLUMN public_token SET NOT NULL,
    ADD CONSTRAINT uq_reservations_public_token UNIQUE (public_token);

CREATE INDEX idx_reservations_tenant_created ON reservations (tenant_id, created_at DESC);

-- 6. Payment Intents: add tenant_id
ALTER TABLE payment_intents
    ADD COLUMN tenant_id UUID NOT NULL DEFAULT '00000000-0000-0000-0000-000000000001' REFERENCES tenants(id);

ALTER TABLE payment_intents
    ALTER COLUMN tenant_id DROP DEFAULT;

CREATE INDEX idx_payment_intents_tenant_settled
    ON payment_intents (tenant_id, settled_at)
    WHERE status = 'SUCCEEDED';

-- 7. Ledger Entries: add tenant_id
ALTER TABLE ledger_entries
    ADD COLUMN tenant_id UUID NOT NULL DEFAULT '00000000-0000-0000-0000-000000000001' REFERENCES tenants(id);

ALTER TABLE ledger_entries
    ALTER COLUMN tenant_id DROP DEFAULT,
    DROP CONSTRAINT uq_ledger_entries_ref,
    ADD CONSTRAINT uq_ledger_entries_tenant_ref UNIQUE (tenant_id, reference_type, reference_id);

CREATE INDEX idx_ledger_entries_tenant_created ON ledger_entries (tenant_id, created_at DESC);

-- 8. Idempotency Keys: scope by (tenant_id, scope, idempotency_key)
ALTER TABLE idempotency_keys
    ADD COLUMN tenant_id UUID NOT NULL DEFAULT '00000000-0000-0000-0000-000000000001' REFERENCES tenants(id);

ALTER TABLE idempotency_keys
    ALTER COLUMN tenant_id DROP DEFAULT,
    DROP CONSTRAINT uq_idempotency_scope_key,
    ADD CONSTRAINT uq_idempotency_tenant_scope_key UNIQUE (tenant_id, scope, idempotency_key);

-- 9. Reconciliation Runs: scope by tenant_id
ALTER TABLE reconciliation_runs
    ADD COLUMN tenant_id UUID NOT NULL DEFAULT '00000000-0000-0000-0000-000000000001' REFERENCES tenants(id);

ALTER TABLE reconciliation_runs
    ALTER COLUMN tenant_id DROP DEFAULT,
    DROP CONSTRAINT reconciliation_runs_source_file_hash_key,
    ADD CONSTRAINT uq_reconciliation_tenant_hash UNIQUE (tenant_id, source_file_hash);

CREATE INDEX idx_reconciliation_runs_tenant_created ON reconciliation_runs (tenant_id, created_at DESC);

-- 10. Outbox Events: attach tenant_id
ALTER TABLE outbox_events
    ADD COLUMN tenant_id UUID REFERENCES tenants(id);
