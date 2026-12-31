-- Villagov V7: Google OAuth Identities, Refresh Token Rotation, and Calendar/Phone Performance Indexes

-- 1. External OAuth identities (Google Sign-In; Apple Sign-In skipped due to paid Developer Program)
CREATE TABLE user_oauth_identities (
    id                UUID         PRIMARY KEY,
    user_id           UUID         NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    provider          VARCHAR(32)  NOT NULL CHECK (provider IN ('GOOGLE')),
    provider_subject  VARCHAR(255) NOT NULL,
    email             VARCHAR(255) NOT NULL,
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_oauth_provider_subject UNIQUE (provider, provider_subject),
    CONSTRAINT uq_oauth_user_provider UNIQUE (user_id, provider)
);

-- 2. Opaque rotating refresh tokens (SHA-256 hash only; raw token never persisted)
CREATE TABLE refresh_tokens (
    id          UUID        PRIMARY KEY,
    user_id     UUID        NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    token_hash  VARCHAR(64) NOT NULL UNIQUE,
    expires_at  TIMESTAMPTZ NOT NULL,
    revoked_at  TIMESTAMPTZ,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_refresh_tokens_user_active
    ON refresh_tokens (user_id, expires_at DESC)
    WHERE revoked_at IS NULL;

-- 3. Covering partial index for reservation paid-amount aggregation (calendar + list reads)
CREATE INDEX idx_payment_intents_res_succeeded
    ON payment_intents (reservation_id)
    INCLUDE (kind, amount_try)
    WHERE status = 'SUCCEEDED';

-- 4. Functional index for normalized last-10-digits WhatsApp phone login
CREATE INDEX idx_tenants_wa_last10
    ON tenants (RIGHT(REGEXP_REPLACE(COALESCE(whatsapp_phone, ''), '[^0-9]', '', 'g'), 10))
    WHERE whatsapp_phone IS NOT NULL;
