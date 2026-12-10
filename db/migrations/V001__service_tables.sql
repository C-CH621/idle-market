CREATE TABLE identity.users (
    id VARCHAR(64) PRIMARY KEY,
    username VARCHAR(80) NOT NULL UNIQUE,
    password_hash VARCHAR(512) NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
ALTER TABLE identity.users OWNER TO identity_app;
CREATE TABLE trade.catalog_versions (
    version VARCHAR(40) PRIMARY KEY,
    source_sha256 CHAR(64) NOT NULL,
    imported_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE trade.categories (
    id VARCHAR(32) PRIMARY KEY,
    label VARCHAR(100) NOT NULL,
    catalog_version VARCHAR(40) NOT NULL REFERENCES trade.catalog_versions(version)
);
CREATE TABLE trade.skus (
    id VARCHAR(100) PRIMARY KEY,
    category_id VARCHAR(32) NOT NULL REFERENCES trade.categories(id),
    label VARCHAR(200) NOT NULL,
    configuration_json TEXT NOT NULL,
    catalog_version VARCHAR(40) NOT NULL REFERENCES trade.catalog_versions(version)
);
CREATE TABLE trade.fields (
    id VARCHAR(100) PRIMARY KEY,
    category_id VARCHAR(32) NOT NULL REFERENCES trade.categories(id),
    label VARCHAR(100) NOT NULL,
    selection VARCHAR(10) NOT NULL CHECK (selection IN ('single', 'multi')),
    kind VARCHAR(20) NOT NULL CHECK (kind IN ('configuration', 'condition')),
    required BOOLEAN NOT NULL,
    catalog_version VARCHAR(40) NOT NULL REFERENCES trade.catalog_versions(version)
);
CREATE TABLE trade.options (
    id VARCHAR(100) PRIMARY KEY,
    field_id VARCHAR(100) NOT NULL REFERENCES trade.fields(id),
    label VARCHAR(100) NOT NULL,
    catalog_version VARCHAR(40) NOT NULL REFERENCES trade.catalog_versions(version)
);
CREATE TABLE trade.field_skus (
    field_id VARCHAR(100) NOT NULL REFERENCES trade.fields(id),
    sku_id VARCHAR(100) NOT NULL REFERENCES trade.skus(id),
    PRIMARY KEY (field_id, sku_id)
);
CREATE TABLE trade.option_skus (
    option_id VARCHAR(100) NOT NULL REFERENCES trade.options(id),
    sku_id VARCHAR(100) NOT NULL REFERENCES trade.skus(id),
    PRIMARY KEY (option_id, sku_id)
);
CREATE TABLE trade.option_exclusions (
    group_id VARCHAR(120) NOT NULL,
    field_id VARCHAR(100) NOT NULL REFERENCES trade.fields(id),
    exclusive_option_id VARCHAR(100) NOT NULL REFERENCES trade.options(id),
    conflicting_option_id VARCHAR(100) NOT NULL REFERENCES trade.options(id),
    PRIMARY KEY (group_id, conflicting_option_id)
);
CREATE TABLE trade.listings (
    id VARCHAR(64) PRIMARY KEY,
    seller_id VARCHAR(64) NOT NULL,
    sku_id VARCHAR(100) NOT NULL REFERENCES trade.skus(id),
    catalog_version VARCHAR(40) NOT NULL REFERENCES trade.catalog_versions(version),
    option_ids_json TEXT NOT NULL,
    option_labels_json TEXT NOT NULL,
    title VARCHAR(160) NOT NULL,
    description TEXT NOT NULL,
    price_fen BIGINT NOT NULL CHECK (price_fen > 0),
    status VARCHAR(20) NOT NULL DEFAULT 'ON_SALE' CHECK (status IN ('ON_SALE', 'LOCKED', 'SOLD')),
    locked_order_id VARCHAR(64),
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE trade.orders (
    id VARCHAR(64) PRIMARY KEY,
    listing_id VARCHAR(64) NOT NULL REFERENCES trade.listings(id),
    buyer_id VARCHAR(64) NOT NULL,
    idempotency_key VARCHAR(120) NOT NULL,
    price_fen BIGINT NOT NULL CHECK (price_fen > 0),
    status VARCHAR(20) NOT NULL CHECK (status IN ('PENDING', 'COMPLETED', 'CANCELLED')),
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (buyer_id, idempotency_key)
);
CREATE UNIQUE INDEX one_active_order_per_listing ON trade.orders(listing_id) WHERE status IN ('PENDING', 'COMPLETED');
CREATE TABLE trade.mock_samples (
    sample_version VARCHAR(40) NOT NULL,
    sample_id VARCHAR(100) NOT NULL,
    category_id VARCHAR(32) NOT NULL REFERENCES trade.categories(id),
    sku_id VARCHAR(100) NOT NULL REFERENCES trade.skus(id),
    condition_id VARCHAR(100) NOT NULL REFERENCES trade.options(id),
    defect_group VARCHAR(40) NOT NULL,
    sold_on DATE NOT NULL,
    price_fen BIGINT NOT NULL CHECK (price_fen > 0),
    source VARCHAR(16) NOT NULL DEFAULT 'SIMULATED' CHECK (source = 'SIMULATED'),
    PRIMARY KEY (sample_version, sample_id)
);
ALTER TABLE trade.catalog_versions OWNER TO trade_app;
ALTER TABLE trade.categories OWNER TO trade_app;
ALTER TABLE trade.skus OWNER TO trade_app;
ALTER TABLE trade.fields OWNER TO trade_app;
ALTER TABLE trade.options OWNER TO trade_app;
ALTER TABLE trade.field_skus OWNER TO trade_app;
ALTER TABLE trade.option_skus OWNER TO trade_app;
ALTER TABLE trade.option_exclusions OWNER TO trade_app;
ALTER TABLE trade.listings OWNER TO trade_app;
ALTER TABLE trade.orders OWNER TO trade_app;
ALTER TABLE trade.mock_samples OWNER TO trade_app;
