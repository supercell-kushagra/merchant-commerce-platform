-- Merchant module: one store per merchant user account. Other modules reference merchants by ID only
-- (no cross-module foreign keys), so each module's tables stay owned and changed by that module alone.

CREATE TABLE merchant_merchant (
    id            UUID         NOT NULL,
    owner_user_id UUID         NOT NULL,
    name          VARCHAR(100) NOT NULL,
    status        VARCHAR(20)  NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL,
    updated_at    TIMESTAMPTZ  NOT NULL,
    CONSTRAINT merchant_merchant_pk PRIMARY KEY (id),
    CONSTRAINT merchant_merchant_status_ck CHECK (status IN ('PENDING', 'ACTIVE', 'SUSPENDED'))
);

-- One store per merchant account.
CREATE UNIQUE INDEX merchant_merchant_owner_ux ON merchant_merchant (owner_user_id);
CREATE INDEX merchant_merchant_status_ix ON merchant_merchant (status);
