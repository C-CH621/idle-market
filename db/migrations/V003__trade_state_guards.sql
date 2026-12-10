-- Existing V001/V002 remain immutable; preserve the stage 2 persistence fixture.
ALTER TABLE trade.listings ADD CONSTRAINT listing_lock_matches_status CHECK (
    (status='ON_SALE' AND locked_order_id IS NULL)
    OR (status IN ('LOCKED','SOLD') AND locked_order_id IS NOT NULL)
);
CREATE INDEX listings_on_sale_sku_created ON trade.listings(sku_id,created_at) WHERE status='ON_SALE';
CREATE INDEX orders_buyer_created ON trade.orders(buyer_id,created_at);
CREATE INDEX listings_seller ON trade.listings(seller_id);
