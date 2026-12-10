package cn.edu.idle.trade.market;

import cn.edu.idle.common.ApiException;
import cn.edu.idle.common.ChatModeration;
import cn.edu.idle.common.ChatModeration.Decision;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class ChatService {
    private static final String CONVERSATIONS = """
        SELECT c.*,l.title,l.price_fen
        FROM trade.chat_conversations c JOIN trade.listings l ON l.id=c.listing_id
        """;
    private static final String MESSAGES = """
        SELECT id,sender_id,client_id,fingerprint,body,(photo IS NOT NULL) AS has_photo,created_at
        FROM trade.chat_messages
        """;

    private final JdbcTemplate jdbc;
    private final MarketRepository market;
    private final ChatReviewClient review;
    private final TransactionTemplate transaction;

    ChatService(JdbcTemplate jdbc, MarketRepository market, ChatReviewClient review, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.market = market;
        this.review = review;
        this.transaction = new TransactionTemplate(manager);
    }

    record Conversation(String id, String listingId, String title, long priceFen, String buyerId, String sellerId,
                        String updatedAt, long latestMessage, long buyerRead, long sellerRead) {}
    record Message(long id, String senderId, String clientId, String body, boolean hasPhoto, String createdAt) {}
    record SendRequest(String clientId, String text, String photo) {}
    private record Stored(Message message, String fingerprint) {}

    Conversation open(String buyer, String listingId) {
        if (listingId == null || listingId.length() > 64) throw missing();
        var existing = conversationForBuyer(buyer, listingId);
        if (existing.isPresent()) return existing.get();
        var listing = market.listing(listingId).orElseThrow(ChatService::missing);
        if (listing.sellerId().equals(buyer)) throw new ApiException(400, "CHAT_SELF", "不能与自己开启对话");
        if (!listing.status().equals("ON_SALE"))
            throw new ApiException(409, "CHAT_LISTING_UNAVAILABLE", "目前只能对在售商品发起新对话");
        String id = UUID.randomUUID().toString();
        try {
            jdbc.update("INSERT INTO trade.chat_conversations(id,listing_id,buyer_id,seller_id) VALUES (?,?,?,?)",
                id, listingId, buyer, listing.sellerId());
        } catch (DuplicateKeyException concurrent) {
            return conversationForBuyer(buyer, listingId).orElseThrow(() -> concurrent);
        }
        return requireMember(id, buyer);
    }

    List<Conversation> inbox(String user, int offset) {
        if (offset < 0 || offset > 20_000) throw new ApiException(400, "INVALID_PAGE", "页码超出范围");
        return jdbc.query(CONVERSATIONS + "WHERE c.buyer_id=? OR (c.seller_id=? AND c.latest_message>0) ORDER BY c.updated_at DESC,c.id LIMIT 50 OFFSET ?",
            this::mapConversation, user, user, offset);
    }

    boolean hasUnread(String user) {
        return !jdbc.queryForList("""
            SELECT id FROM trade.chat_conversations
            WHERE (buyer_id=? AND latest_message>buyer_read)
               OR (seller_id=? AND latest_message>seller_read) LIMIT 1
            """, String.class, user, user).isEmpty();
    }

    List<Message> history(String id, String user, Long before) {
        requireMember(id, user);
        if (before != null && before < 1) throw new ApiException(400, "INVALID_PAGE", "消息分页参数无效");
        var items = recentMessages(id, before, 40).stream().map(Stored::message).toList();
        return items.reversed();
    }

    void markRead(String id, String user, long lastSeen) {
        var conversation = requireMember(id, user);
        if (lastSeen < 1 || lastSeen > conversation.latestMessage())
            throw new ApiException(400, "INVALID_READ_POSITION", "消息位置无效");
        jdbc.update(conversation.buyerId().equals(user)
            ? "UPDATE trade.chat_conversations SET buyer_read=? WHERE id=? AND buyer_read<?"
            : "UPDATE trade.chat_conversations SET seller_read=? WHERE id=? AND seller_read<?",
            lastSeen, id, lastSeen);
    }

    byte[] photo(String id, String user, long messageId) {
        requireMember(id, user);
        return jdbc.queryForList("SELECT photo FROM trade.chat_messages WHERE conversation_id=? AND id=? AND photo IS NOT NULL",
            String.class, id, messageId).stream().findFirst().map(Base64.getDecoder()::decode).orElseThrow(ChatService::missing);
    }

    Message send(String id, String user, SendRequest request) {
        requireMember(id, user);
        if (request == null || !canonicalUuid(request.clientId()))
            throw new ApiException(400, "INVALID_CHAT_MESSAGE", "消息标识无效");
        String text = request.text() == null ? "" : request.text().strip();
        if (text.length() > ChatModeration.MAX_TEXT || text.isBlank() && request.photo() == null)
            throw new ApiException(400, "INVALID_CHAT_MESSAGE", "请输入消息或选择照片，文字最多 1200 字");
        if (request.photo() != null && request.photo().length() > ChatModeration.MAX_PHOTO)
            throw new ApiException(400, "INVALID_PHOTO", "照片过大，请缩小后再发送");
        check(ChatSafety.ruleCheck(text));
        String fingerprint = fingerprint(text, request.photo());
        var prior = findMessage(id, user, request.clientId());
        if (prior.isPresent()) return replay(prior.get(), fingerprint);
        review.reserveAttempt(user);
        String jpeg = normalizePhoto(request.photo());

        var previous = recentMessages(id, null, 6);
        long lastMessage = previous.isEmpty() ? 0 : previous.getFirst().message().id();
        var context = new ArrayList<String>();
        for (var stored : previous.reversed()) {
            if (stored.message().body() != null) context.add(stored.message().body());
        }
        check(review.review(new ChatModeration.Request(text, jpeg, context)));

        return transaction.execute(status -> {
            long latest = jdbc.queryForObject("SELECT latest_message FROM trade.chat_conversations WHERE id=? FOR UPDATE",
                Long.class, id);
            var repeated = findMessage(id, user, request.clientId());
            if (repeated.isPresent()) return replay(repeated.get(), fingerprint);
            if (latest != lastMessage)
                throw new ApiException(409, "CHAT_CONTEXT_UPDATED", "对话有新消息，请查看后重新发送");
            jdbc.update("INSERT INTO trade.chat_messages(conversation_id,sender_id,client_id,fingerprint,body,photo) VALUES (?,?,?,?,?,?)",
                id, user, request.clientId(), fingerprint, text.isEmpty() ? null : text, jpeg);
            var saved = findMessage(id, user, request.clientId()).orElseThrow().message();
            jdbc.update("""
                UPDATE trade.chat_conversations SET latest_message=?,updated_at=CURRENT_TIMESTAMP,
                    buyer_read=CASE WHEN buyer_id=? THEN ? ELSE buyer_read END,
                    seller_read=CASE WHEN seller_id=? THEN ? ELSE seller_read END WHERE id=?
                """, saved.id(), user, saved.id(), user, saved.id(), id);
            return saved;
        });
    }

    private String normalizePhoto(String photo) {
        if (photo == null) return null;
        var jpeg = ListingPhotos.normalize(List.of(photo)).getFirst();
        try {
            if (ChatSafety.hasQrCode(jpeg)) check(Decision.CONTACT);
            return jpeg;
        } catch (IOException invalid) {
            throw new ApiException(400, "INVALID_PHOTO", "无法审核这张照片，请更换图片");
        }
    }

    private static void check(Decision decision) {
        if (decision == Decision.ALLOW) return;
        String message = switch (decision) {
            case CONTACT -> "请移除微信号、二维码或其他站外联系方式后再发送";
            case PAYMENT -> "请移除银行卡号或收付款信息后再发送";
            case OFF_PLATFORM -> "请在平台内沟通和确认交易，勿引导私下交易";
            default -> "这条消息未通过审核，请删除可能包含联系方式或收付款信息的内容后重试";
        };
        throw new ApiException(422, "CHAT_BLOCKED", message);
    }

    private static Message replay(Stored stored, String fingerprint) {
        if (!stored.fingerprint().equals(fingerprint))
            throw new ApiException(409, "CHAT_MESSAGE_CONFLICT", "这条消息的内容已变更，请重新发送");
        return stored.message();
    }

    private Conversation requireMember(String id, String user) {
        if (!canonicalUuid(id)) throw missing();
        return jdbc.query(CONVERSATIONS + "WHERE c.id=? AND (c.buyer_id=? OR c.seller_id=?)",
            this::mapConversation, id, user, user).stream().findFirst().orElseThrow(ChatService::missing);
    }

    private Optional<Conversation> conversationForBuyer(String buyer, String listingId) {
        return jdbc.query(CONVERSATIONS + "WHERE c.listing_id=? AND c.buyer_id=?",
            this::mapConversation, listingId, buyer).stream().findFirst();
    }

    private Optional<Stored> findMessage(String id, String sender, String clientId) {
        return jdbc.query(MESSAGES + "WHERE conversation_id=? AND sender_id=? AND client_id=?",
            this::mapMessage, id, sender, clientId).stream().findFirst();
    }

    private List<Stored> recentMessages(String id, Long before, int limit) {
        if (before == null) return jdbc.query(MESSAGES + "WHERE conversation_id=? ORDER BY id DESC LIMIT ?", this::mapMessage, id, limit);
        return jdbc.query(MESSAGES + "WHERE conversation_id=? AND id<? ORDER BY id DESC LIMIT ?", this::mapMessage, id, before, limit);
    }

    private Conversation mapConversation(ResultSet row, int ignored) throws SQLException {
        return new Conversation(row.getString("id"), row.getString("listing_id"), row.getString("title"), row.getLong("price_fen"),
            row.getString("buyer_id"), row.getString("seller_id"), row.getTimestamp("updated_at").toInstant().toString(),
            row.getLong("latest_message"), row.getLong("buyer_read"), row.getLong("seller_read"));
    }

    private Stored mapMessage(ResultSet row, int ignored) throws SQLException {
        return new Stored(new Message(row.getLong("id"), row.getString("sender_id"), row.getString("client_id"),
            row.getString("body"), row.getBoolean("has_photo"), row.getTimestamp("created_at").toInstant().toString()),
            row.getString("fingerprint"));
    }

    private static boolean canonicalUuid(String id) {
        if (id == null || id.length() != 36) return false;
        try { return UUID.fromString(id).toString().equals(id); }
        catch (IllegalArgumentException invalid) { return false; }
    }

    private static String fingerprint(String text, String jpeg) {
        try {
            var hash = MessageDigest.getInstance("SHA-256");
            byte[] textBytes = text.getBytes(StandardCharsets.UTF_8);
            hash.update(java.nio.ByteBuffer.allocate(4).putInt(textBytes.length).array());
            hash.update(textBytes);
            if (jpeg != null) hash.update(jpeg.getBytes(StandardCharsets.US_ASCII));
            return HexFormat.of().formatHex(hash.digest());
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private static ApiException missing() {
        return new ApiException(404, "CHAT_NOT_FOUND", "对话或照片不存在");
    }
}
