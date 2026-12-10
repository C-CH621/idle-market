CREATE TABLE trade.wishlists (
    user_id VARCHAR(64) NOT NULL,
    listing_id VARCHAR(64) NOT NULL REFERENCES trade.listings(id) ON DELETE CASCADE,
    saved_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (user_id, listing_id)
);
CREATE INDEX wishlists_recent ON trade.wishlists(user_id, saved_at DESC, listing_id);
ALTER TABLE trade.wishlists OWNER TO trade_app;
