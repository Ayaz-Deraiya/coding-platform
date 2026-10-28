ALTER TABLE problems ADD COLUMN catalog_order bigserial;
CREATE UNIQUE INDEX problems_catalog_order_idx ON problems(catalog_order);
