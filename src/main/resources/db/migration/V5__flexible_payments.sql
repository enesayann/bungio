-- Villagov V5: Flexible manual payments, operator total overrides, and frozen cancellation deposit ratio

-- 1. Make legacy deposit_amount_try nullable (existing CHECK passes for NULL; new holds leave it NULL)
ALTER TABLE reservations
    ALTER COLUMN deposit_amount_try DROP NOT NULL,
    ALTER COLUMN deposit_amount_try SET DEFAULT NULL;

-- 2. Freeze property deposit_ratio on each reservation for cancellation fee calculation
ALTER TABLE reservations
    ADD COLUMN cancel_deposit_ratio NUMERIC(4, 2) NOT NULL DEFAULT 0.30
        CHECK (cancel_deposit_ratio > 0 AND cancel_deposit_ratio <= 1.00);

UPDATE reservations r
   SET cancel_deposit_ratio = p.deposit_ratio
  FROM properties p
 WHERE p.id = r.property_id;

-- 3. Allow flexible PAYMENT kind alongside legacy DEPOSIT, REMAINDER, and REFUND
DO $$
DECLARE
    v_conname TEXT;
BEGIN
    SELECT c.conname
      INTO v_conname
      FROM pg_constraint c
     WHERE c.conrelid = 'payment_intents'::regclass
       AND c.contype = 'c'
       AND pg_get_constraintdef(c.oid) LIKE '%kind%';

    IF v_conname IS NOT NULL THEN
        EXECUTE format('ALTER TABLE payment_intents DROP CONSTRAINT %I', v_conname);
    END IF;
END $$;

ALTER TABLE payment_intents
    ADD CONSTRAINT chk_payment_intents_kind
        CHECK (kind IN ('PAYMENT', 'DEPOSIT', 'REMAINDER', 'REFUND'));

-- 4. Replace single-deposit / single-remainder indexes with one-in-flight-payment guard
DROP INDEX IF EXISTS uq_payment_intents_active_deposit;
DROP INDEX IF EXISTS uq_payment_intents_active_remainder;

CREATE UNIQUE INDEX uq_payment_intents_one_in_flight_payment
    ON payment_intents (reservation_id)
    WHERE kind <> 'REFUND' AND status IN ('PENDING', 'UNKNOWN');
