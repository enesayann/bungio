-- Villagov V6: Multi-business support per tenant with composite foreign key on properties

CREATE TABLE businesses (
    id              UUID         PRIMARY KEY,
    tenant_id       UUID         NOT NULL REFERENCES tenants(id),
    name            VARCHAR(160) NOT NULL,
    whatsapp_phone  VARCHAR(32),
    iban_info       VARCHAR(120),
    account_holder  VARCHAR(160),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_businesses_id_tenant UNIQUE (id, tenant_id)
);

CREATE INDEX idx_businesses_tenant ON businesses (tenant_id, created_at ASC);

-- Create one default business per existing tenant by copying tenant contact/payment details
INSERT INTO businesses (id, tenant_id, name, whatsapp_phone, iban_info, account_holder, created_at)
SELECT gen_random_uuid(), t.id, t.name, t.whatsapp_phone, t.iban_info, t.account_holder, t.created_at
  FROM tenants t;

ALTER TABLE properties
    ADD COLUMN business_id UUID;

UPDATE properties p
   SET business_id = (
       SELECT b.id
         FROM businesses b
        WHERE b.tenant_id = p.tenant_id
        ORDER BY b.created_at ASC, b.id ASC
        LIMIT 1
   )
 WHERE p.business_id IS NULL;

ALTER TABLE properties
    ALTER COLUMN business_id SET NOT NULL,
    ADD CONSTRAINT fk_properties_business_tenant
        FOREIGN KEY (business_id, tenant_id) REFERENCES businesses (id, tenant_id);

CREATE INDEX idx_properties_tenant_business
    ON properties (tenant_id, business_id, created_at DESC);
