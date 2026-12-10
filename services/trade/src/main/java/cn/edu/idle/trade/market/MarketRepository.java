package cn.edu.idle.trade.market;

import java.sql.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class MarketRepository {
    private final JdbcTemplate jdbc;
    public MarketRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }
    public record Listing(String id, String sellerId, String category, String skuId, String catalogVersion,
                          String optionIdsJson, String optionLabelsJson, String title, String description,
                          long priceFen, String status, String lockedOrderId, String createdAt, int photoCount) {}
    public record Order(String orderId, String listingId, String buyerId, String sellerId, String idempotencyKey,
                        String title, long priceFen, String status, String createdAt, String expiresAt,
                        String expiredAt, String meetupAt, String meetupPlace, String meetupNote,
                        String meetupBy, int meetupVersion, boolean meetupConfirmed, boolean overdue) {}
    private static final String LISTING_SELECT = "SELECT l.*,s.category_id,(SELECT COUNT(*) FROM trade.listing_photos p WHERE p.listing_id=l.id) AS photo_count FROM trade.listings l JOIN trade.skus s ON s.id=l.sku_id ";
    private static final String LISTING_COUNT = "SELECT COUNT(*) FROM trade.listings l JOIN trade.skus s ON s.id=l.sku_id ";
    private static final String ORDER_SELECT = "SELECT o.*,l.seller_id,COALESCE(o.listing_title,l.title) AS title,(o.expires_at<=CURRENT_TIMESTAMP) AS overdue FROM trade.orders o JOIN trade.listings l ON l.id=o.listing_id ";
    private static String formatUtc(Timestamp ts) {
        return ts == null ? null : ts.toInstant().toString();
    }
    private Listing mapListing(ResultSet r, int n) throws SQLException {
        return new Listing(r.getString("id"), r.getString("seller_id"), r.getString("category_id"), r.getString("sku_id"),
            r.getString("catalog_version"), r.getString("option_ids_json"), r.getString("option_labels_json"),
            r.getString("title"), r.getString("description"), r.getLong("price_fen"), r.getTimestamp("withdrawn_at") == null ? r.getString("status") : "WITHDRAWN",
            r.getString("locked_order_id"), formatUtc(r.getTimestamp("created_at")), r.getInt("photo_count"));
    }
    private Order mapOrder(ResultSet r, int n) throws SQLException {
        return new Order(r.getString("id"), r.getString("listing_id"), r.getString("buyer_id"), r.getString("seller_id"),
            r.getString("idempotency_key"), r.getString("title"), r.getLong("price_fen"), r.getString("status"),
            formatUtc(r.getTimestamp("created_at")), formatUtc(r.getTimestamp("expires_at")), formatUtc(r.getTimestamp("expired_at")),
            formatUtc(r.getTimestamp("meetup_at")), r.getString("meetup_place"), r.getString("meetup_note"),
            r.getString("meetup_by"), r.getInt("meetup_version"), r.getBoolean("meetup_confirmed"), r.getBoolean("overdue"));
    }
    public void insertListing(Listing l) {
        jdbc.update("INSERT INTO trade.listings(id,seller_id,sku_id,catalog_version,option_ids_json,option_labels_json,title,description,price_fen) VALUES (?,?,?,?,?,?,?,?,?)",
            l.id(), l.sellerId(), l.skuId(), l.catalogVersion(), l.optionIdsJson(), l.optionLabelsJson(), l.title(), l.description(), l.priceFen());
    }
    public int editListing(String id, String seller, String title, String description, long price) {
        return jdbc.update("UPDATE trade.listings SET title=?,description=?,price_fen=? WHERE id=? AND seller_id=? AND status='ON_SALE' AND withdrawn_at IS NULL",
            title, description, price, id, seller);
    }
    public int withdrawListing(String id, String seller) {
        return jdbc.update("UPDATE trade.listings SET withdrawn_at=CURRENT_TIMESTAMP WHERE id=? AND seller_id=? AND status='ON_SALE' AND withdrawn_at IS NULL",
            id, seller);
    }
    public void insertPhoto(String id, int slot, String photo) {
        jdbc.update("INSERT INTO trade.listing_photos(listing_id,slot,jpeg_base64) VALUES (?,?,?)", id, slot, photo);
    }
    public Optional<String> photo(String id, int slot) {
        return jdbc.queryForList("SELECT jpeg_base64 FROM trade.listing_photos WHERE listing_id=? AND slot=?",
            String.class, id, slot).stream().findFirst();
    }
    public Optional<Listing> listing(String id) {
        return jdbc.query(LISTING_SELECT + "WHERE l.id=?", this::mapListing, id).stream().findFirst();
    }
    public List<Listing> ownedListings(String seller, String status, int limit, int offset) {
        String criteria = switch (status) {
            case "" -> "";
            case "WITHDRAWN" -> " AND l.withdrawn_at IS NOT NULL";
            default -> " AND l.withdrawn_at IS NULL AND l.status=?";
        };
        String sql = LISTING_SELECT + "WHERE l.seller_id=?" + criteria + " ORDER BY l.created_at DESC,l.id LIMIT ? OFFSET ?";
        if (status.isEmpty() || status.equals("WITHDRAWN")) return jdbc.query(sql, this::mapListing, seller, limit, offset);
        return jdbc.query(sql, this::mapListing, seller, status, limit, offset);
    }
    public List<Listing> wishlist(String user, int limit, int offset) {
        return jdbc.query(LISTING_SELECT + "JOIN trade.wishlists w ON w.listing_id=l.id WHERE w.user_id=? ORDER BY w.saved_at DESC,w.listing_id LIMIT ? OFFSET ?",
            this::mapListing, user, limit, offset);
    }
    public List<String> savedListingIds(String user, List<String> ids) {
        var parameters = new ArrayList<Object>();
        parameters.add(user);
        parameters.addAll(ids);
        String slots = String.join(",", Collections.nCopies(ids.size(), "?"));
        return jdbc.queryForList("SELECT listing_id FROM trade.wishlists WHERE user_id=? AND listing_id IN (" + slots + ")",
            String.class, parameters.toArray());
    }
    public void saveListing(String user, String listingId) {
        jdbc.update("INSERT INTO trade.wishlists(user_id,listing_id) VALUES (?,?)", user, listingId);
    }
    public void removeSavedListing(String user, String listingId) {
        jdbc.update("DELETE FROM trade.wishlists WHERE user_id=? AND listing_id=?", user, listingId);
    }
    public List<Listing> search(String category, String keyword, int limit, int offset) {
        var sql = new StringBuilder(LISTING_SELECT).append("WHERE l.status='ON_SALE' AND l.withdrawn_at IS NULL");
        var parameters = new ArrayList<Object>();
        appendSearchCriteria(sql, parameters, category, keyword);
        sql.append(" ORDER BY l.created_at DESC,l.id LIMIT ? OFFSET ?");
        parameters.add(limit);
        parameters.add(offset);
        return jdbc.query(sql.toString(), this::mapListing, parameters.toArray());
    }
    public long countSearch(String category, String keyword) {
        var sql = new StringBuilder(LISTING_COUNT).append("WHERE l.status='ON_SALE' AND l.withdrawn_at IS NULL");
        var parameters = new ArrayList<Object>();
        appendSearchCriteria(sql, parameters, category, keyword);
        Long count = jdbc.queryForObject(sql.toString(), Long.class, parameters.toArray());
        return count == null ? 0L : count;
    }
    private static void appendSearchCriteria(StringBuilder sql, List<Object> parameters, String category, String keyword) {
        // openGauss's A compatibility treats empty strings as NULL. Omit optional predicates instead of comparing with ''.
        if (category != null && !category.isEmpty()) {
            sql.append(" AND s.category_id=?");
            parameters.add(category);
        }
        if (keyword != null && !keyword.isBlank()) {
            // Escape SQL LIKE metacharacters, so a keyword remains a literal substring.
            var pattern = "%" + keyword.toLowerCase(Locale.ROOT).replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
            sql.append(" AND (LOWER(l.title) LIKE ? ESCAPE '!' OR LOWER(l.description) LIKE ? ESCAPE '!')");
            parameters.add(pattern);
            parameters.add(pattern);
        }
    }
    public List<Listing> searchActive(String category, String keyword, Long maxPriceFen, List<String> matchingSkuIds, int limit) {
        var sql = new StringBuilder(LISTING_SELECT).append("WHERE l.status='ON_SALE' AND l.withdrawn_at IS NULL");
        var parameters = new ArrayList<Object>();
        if (category != null && !category.isEmpty()) {
            sql.append(" AND s.category_id=?");
            parameters.add(category);
        }
        if (keyword != null && !keyword.isBlank()) {
            var pattern = "%" + keyword.toLowerCase(Locale.ROOT).replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
            sql.append(" AND (LOWER(l.title) LIKE ? ESCAPE '!' OR LOWER(l.description) LIKE ? ESCAPE '!'");
            parameters.add(pattern);
            parameters.add(pattern);
            if (matchingSkuIds != null && !matchingSkuIds.isEmpty()) {
                sql.append(" OR l.sku_id IN (")
                    .append(String.join(",", Collections.nCopies(matchingSkuIds.size(), "?")))
                    .append(")");
                parameters.addAll(matchingSkuIds);
            }
            sql.append(")");
        }
        if (maxPriceFen != null) {
            sql.append(" AND l.price_fen<=?");
            parameters.add(maxPriceFen);
        }
        sql.append(" ORDER BY l.created_at DESC,l.id LIMIT ?");
        parameters.add(limit);
        return jdbc.query(sql.toString(), this::mapListing, parameters.toArray());
    }
    public List<Long> activePricesBySku(String skuId) {
        return jdbc.queryForList(
            "SELECT price_fen FROM trade.listings WHERE status='ON_SALE' AND withdrawn_at IS NULL AND sku_id=? ORDER BY price_fen ASC",
            Long.class, skuId);
    }
    public Optional<Order> byKey(String buyer, String key) {
        return jdbc.query(ORDER_SELECT + "WHERE o.buyer_id=? AND o.idempotency_key=?", this::mapOrder, buyer, key).stream().findFirst();
    }
    public Optional<Order> order(String id) {
        return jdbc.query(ORDER_SELECT + "WHERE o.id=?", this::mapOrder, id).stream().findFirst();
    }
    public List<Order> myOrders(String user, int limit, int offset) {
        return jdbc.query(ORDER_SELECT + "WHERE o.buyer_id=? OR l.seller_id=? ORDER BY o.created_at DESC,o.id LIMIT ? OFFSET ?", this::mapOrder, user, user, limit, offset);
    }
    public void lockListingForPurchase(String id) {
        jdbc.queryForList("SELECT id FROM trade.listings WHERE id=? FOR UPDATE", id);
    }
    public int lockListing(String id, String orderId) {
        return jdbc.update("UPDATE trade.listings SET status='LOCKED',locked_order_id=? WHERE id=? AND status='ON_SALE' AND locked_order_id IS NULL AND withdrawn_at IS NULL", orderId, id);
    }
    public void insertOrder(String id, Listing listing, String buyer, String key) {
        jdbc.update("INSERT INTO trade.orders(id,listing_id,buyer_id,idempotency_key,price_fen,status,expires_at,listing_title) VALUES (?,?,?,?,?,'PENDING',CURRENT_TIMESTAMP + INTERVAL '48 hours',?)",
            id, listing.id(), buyer, key, listing.priceFen(), listing.title());
    }
    public void lockForTransition(String orderId) {
        // All writes acquire listing before order, including when a cancelled listing is bought again.
        jdbc.queryForList("SELECT id FROM trade.listings WHERE id=(SELECT listing_id FROM trade.orders WHERE id=?) FOR UPDATE", orderId);
        jdbc.queryForList("SELECT id FROM trade.orders WHERE id=? FOR UPDATE", orderId);
    }
    public int updateOrder(String id, String status) {
        return jdbc.update("UPDATE trade.orders SET status=? WHERE id=? AND status='PENDING'", status, id);
    }
    public List<String> overdueOrders() {
        return jdbc.queryForList("SELECT id FROM trade.orders WHERE status='PENDING' AND expires_at<=CURRENT_TIMESTAMP ORDER BY expires_at,id LIMIT 100",
            String.class);
    }
    public int expireOrder(String id) {
        return jdbc.update("UPDATE trade.orders SET status='CANCELLED',expired_at=CURRENT_TIMESTAMP WHERE id=? AND status='PENDING' AND expires_at<=CURRENT_TIMESTAMP", id);
    }
    public void proposeMeetup(String id, String by, Timestamp at, String place, String note) {
        jdbc.update("UPDATE trade.orders SET meetup_at=?,meetup_place=?,meetup_note=?,meetup_by=?,meetup_version=meetup_version+1,meetup_confirmed=FALSE WHERE id=?",
            at, place, note, by, id);
    }
    public void acceptMeetup(String id) {
        jdbc.update("UPDATE trade.orders SET meetup_confirmed=TRUE WHERE id=?", id);
    }
    public int releaseOrSell(String listingId, String orderId, boolean complete) {
        return jdbc.update("UPDATE trade.listings SET status=?,locked_order_id=? WHERE id=? AND status='LOCKED' AND locked_order_id=?",
            complete ? "SOLD" : "ON_SALE", complete ? orderId : null, listingId, orderId);
    }
}
