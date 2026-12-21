-- Catalog module: an optional product photo. Merchants pick from the marketplace's own photo library
-- (served by the frontend under /product-images/<key>.webp); the allowed keys live in ProductImages.
-- Storing a key instead of a URL means no merchant can make customers' browsers load an arbitrary
-- third-party address.

ALTER TABLE catalog_product ADD COLUMN image_key VARCHAR(40);
ALTER TABLE catalog_product ADD CONSTRAINT catalog_product_image_key_ck CHECK (image_key ~ '^[a-z0-9-]{1,40}$');
