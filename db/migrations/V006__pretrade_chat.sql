CREATE TABLE trade.chat_conversations (
    id VARCHAR(64) PRIMARY KEY,
    listing_id VARCHAR(64) NOT NULL REFERENCES trade.listings(id) ON DELETE CASCADE,
    buyer_id VARCHAR(64) NOT NULL,
    seller_id VARCHAR(64) NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    latest_message BIGINT NOT NULL DEFAULT 0,
    buyer_read BIGINT NOT NULL DEFAULT 0,
    seller_read BIGINT NOT NULL DEFAULT 0,
    UNIQUE (listing_id, buyer_id),
    CHECK (buyer_id <> seller_id)
);
CREATE INDEX chat_buyer_inbox ON trade.chat_conversations(buyer_id, updated_at);
CREATE INDEX chat_seller_inbox ON trade.chat_conversations(seller_id, updated_at);
ALTER TABLE trade.chat_conversations OWNER TO trade_app;

CREATE TABLE trade.chat_messages (
    id BIGSERIAL PRIMARY KEY,
    conversation_id VARCHAR(64) NOT NULL REFERENCES trade.chat_conversations(id) ON DELETE CASCADE,
    sender_id VARCHAR(64) NOT NULL,
    client_id VARCHAR(36) NOT NULL,
    fingerprint CHAR(64) NOT NULL,
    body VARCHAR(1200),
    photo TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CHECK (body IS NOT NULL OR photo IS NOT NULL),
    UNIQUE (conversation_id, sender_id, client_id)
);
CREATE INDEX chat_message_history ON trade.chat_messages(conversation_id, id DESC);
ALTER TABLE trade.chat_messages OWNER TO trade_app;
