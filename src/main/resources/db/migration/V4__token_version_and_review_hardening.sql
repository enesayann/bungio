-- Villagov V4: Immediate JWT revocation (token_version) and public HOLD rate-limit index

ALTER TABLE users
    ADD COLUMN token_version INT NOT NULL DEFAULT 1;

CREATE INDEX idx_reservations_active_hold_phone
    ON reservations (tenant_id, property_id)
    WHERE status = 'HOLD';
