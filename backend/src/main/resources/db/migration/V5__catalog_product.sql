-- Catalog module: products and their current prices. Money is stored as integer paise (INR minor units).

CREATE TABLE catalog_product (
    id          UUID          NOT NULL,
    merchant_id UUID          NOT NULL,
    name        VARCHAR(120)  NOT NULL,
    description VARCHAR(2000) NOT NULL,
    price_paise BIGINT        NOT NULL,
    listed      BOOLEAN       NOT NULL,
    created_at  TIMESTAMPTZ   NOT NULL,
    updated_at  TIMESTAMPTZ   NOT NULL,
    CONSTRAINT catalog_product_pk PRIMARY KEY (id),
    CONSTRAINT catalog_product_price_positive_ck CHECK (price_paise > 0)
);

CREATE INDEX catalog_product_merchant_ix ON catalog_product (merchant_id, created_at DESC);
CREATE INDEX catalog_product_listed_ix ON catalog_product (listed, created_at DESC);
