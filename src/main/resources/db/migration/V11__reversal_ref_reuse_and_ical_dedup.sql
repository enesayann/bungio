-- Villagov V11: Allow reusing bank references after payment reversal while keeping
-- the original provider_tx_id for audit, and deduplicate unchanged iCal conflict alerts.

-- 1. Track reversed status on payment_intents so reversed bank references can be reused
--    without erasing the original provider_tx_id audit trail.
ALTER TABLE payment_intents
    ADD COLUMN is_reversed BOOLEAN NOT NULL DEFAULT FALSE;

UPDATE payment_intents orig
   SET is_reversed = TRUE
 WHERE EXISTS (
     SELECT 1
       FROM payment_intents rev
      WHERE rev.reversed_intent_id = orig.id
        AND rev.kind = 'REVERSAL'
        AND rev.status = 'SUCCEEDED'
 );

DROP INDEX IF EXISTS uq_payment_intents_tenant_provider_tx;

CREATE UNIQUE INDEX uq_payment_intents_tenant_provider_tx
    ON payment_intents (tenant_id, provider_tx_id)
    WHERE provider_tx_id IS NOT NULL AND is_reversed = FALSE;

-- 2. Track last iCal conflict signature so repeated syncs do not spam duplicate outbox events
ALTER TABLE property_ical_feeds
    ADD COLUMN last_conflict_signature VARCHAR(512);
