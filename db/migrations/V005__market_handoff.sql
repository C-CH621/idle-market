ALTER TABLE trade.orders ADD COLUMN expires_at TIMESTAMP;
UPDATE trade.orders SET expires_at = CURRENT_TIMESTAMP + INTERVAL '48 hours' WHERE status = 'PENDING';
ALTER TABLE trade.orders ALTER COLUMN expires_at SET DEFAULT (CURRENT_TIMESTAMP + INTERVAL '48 hours');
ALTER TABLE trade.orders ADD COLUMN expired_at TIMESTAMP;
ALTER TABLE trade.orders ADD COLUMN meetup_at TIMESTAMP;
ALTER TABLE trade.orders ADD COLUMN meetup_place VARCHAR(160);
ALTER TABLE trade.orders ADD COLUMN meetup_note VARCHAR(240);
ALTER TABLE trade.orders ADD COLUMN meetup_by VARCHAR(64);
ALTER TABLE trade.orders ADD COLUMN meetup_version INTEGER NOT NULL DEFAULT 0;
ALTER TABLE trade.orders ADD COLUMN meetup_confirmed BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE trade.orders ADD COLUMN listing_title VARCHAR(160);
CREATE INDEX orders_pending_expiry ON trade.orders(expires_at) WHERE status = 'PENDING';

ALTER TABLE trade.listings ADD COLUMN withdrawn_at TIMESTAMP;

CREATE TABLE trade.listing_photos (
    listing_id VARCHAR(64) NOT NULL REFERENCES trade.listings(id) ON DELETE CASCADE,
    slot INTEGER NOT NULL CHECK (slot BETWEEN 0 AND 3),
    jpeg_base64 TEXT NOT NULL,
    PRIMARY KEY (listing_id, slot)
);
ALTER TABLE trade.listing_photos OWNER TO trade_app;
