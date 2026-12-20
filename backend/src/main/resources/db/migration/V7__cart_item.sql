-- Cart module: one row per product in a customer's cart. The cart only remembers WHAT and HOW MANY;
-- prices are always read fresh from the catalogue, never stored here.

CREATE TABLE cart_item (
    customer_user_id UUID        NOT NULL,
    product_id       UUID        NOT NULL,
    quantity         INTEGER     NOT NULL,
    added_at         TIMESTAMPTZ NOT NULL,
    CONSTRAINT cart_item_pk PRIMARY KEY (customer_user_id, product_id),
    CONSTRAINT cart_item_quantity_ck CHECK (quantity BETWEEN 1 AND 10)
);
