package cn.edu.idle.trade.market;

import cn.edu.idle.common.AiContracts;
import cn.edu.idle.common.ApiException;
import cn.edu.idle.trade.catalog.*;
import cn.edu.idle.trade.quote.FactsService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.sql.Timestamp;
import java.time.Instant;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import static cn.edu.idle.trade.market.MarketRepository.*;

@Service
public class MarketService {
    private final MarketRepository repository;
    private final CatalogService catalog;
    private final FactsService facts;
    private final ObjectMapper json;
    private final TransactionTemplate transaction;
    public MarketService(MarketRepository repository, CatalogService catalog, FactsService facts, ObjectMapper json, PlatformTransactionManager manager) {
        this.repository = repository; this.catalog = catalog; this.facts = facts; this.json = json;
        transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }
    public record PublishRequest(String category, String catalogVersion, String skuId, Map<String, List<String>> selections,
                                 String title, String description, Long priceFen, List<String> photos) {
        public SelectionRequest selection() { return new SelectionRequest(category, catalogVersion, skuId, selections); }
    }
    public record OrderView(String orderId, String listingId, String buyerId, String sellerId,
                            String title, long priceFen, String status, String createdAt, String expiresAt,
                            String expiredAt, Meetup meetup) {}
    public record OrderResult(boolean created, OrderView order) {}
    public record ListingView(String listingId, String sellerId, String category, String skuId, String catalogVersion,
                              Object selections, Object optionLabels, String title, String description, long priceFen,
                              String status, String createdAt, int photoCount) {}

    public record EditListing(String title, String description, Long priceFen) {}
    public record Meetup(String at, String place, String note, String proposedBy, int version, boolean confirmed) {}
    public record MeetupRequest(Instant at, String place, String note, Integer version) {}

    public ValidationResult validate(PublishRequest request) { return catalog.validate(request.selection()); }
    public String publish(String seller, PublishRequest request) {
        if (!validate(request).valid()) throw new ApiException(422, "INVALID_SELECTIONS", "请修正商品选项");
        validateListingText(request.title(), request.description(), request.priceFen());
        var category = catalog.category(request.category()).orElseThrow();
        var labels = new LinkedHashMap<String, Object>();
        for (var field : category.fields()) {
            var selected = request.selections().getOrDefault(field.id(), List.of());
            labels.put(field.id(), Map.of("label", field.label(), "options", field.options().stream().filter(o -> selected.contains(o.id()))
                .map(o -> Map.of("id", o.id(), "label", o.label())).toList()));
        }
        var id = UUID.randomUUID().toString();
        var photos = ListingPhotos.normalize(request.photos());
        transaction.executeWithoutResult(status -> {
            repository.insertListing(new Listing(id, seller, request.category(), request.skuId(), request.catalogVersion(),
                encode(request.selections()), encode(labels), request.title().strip(), request.description().strip(),
                request.priceFen(), "ON_SALE", null, null, photos.size()));
            for (int slot = 0; slot < photos.size(); slot++) repository.insertPhoto(id, slot, photos.get(slot));
        });
        return id;
    }

    private void validateListingText(String title, String description, Long priceFen) {
        if (title == null || title.isBlank() || title.length() > 160
            || description == null || description.isBlank() || description.length() > 10000
            || priceFen == null || priceFen < 1 || priceFen > 100_000_000L)
            throw new ApiException(400, "INVALID_LISTING", "标题 1–160 字，详情 1–10000 字，确认售价须为 1–100000000 的整数分");
    }

    public ListingView edit(String seller, String id, EditListing edit) {
        var current = requireListing(id);
        if (!seller.equals(current.sellerId())) throw new ApiException(403, "FORBIDDEN", "仅卖家可修改商品");
        validateListingText(edit.title(), edit.description(), edit.priceFen());
        if (repository.editListing(id, seller, edit.title().strip(), edit.description().strip(), edit.priceFen()) != 1)
            throw new ApiException(409, "LISTING_UNAVAILABLE", "仅未锁定的在售商品可修改");
        return detail(id);
    }

    public ListingView withdraw(String seller, String id) {
        var current = requireListing(id);
        if (!seller.equals(current.sellerId())) throw new ApiException(403, "FORBIDDEN", "仅卖家可下架商品");
        if (!current.status().equals("WITHDRAWN") && repository.withdrawListing(id, seller) != 1)
            throw new ApiException(409, "LISTING_UNAVAILABLE", "仅未锁定的在售商品可下架");
        return detail(id);
    }

    public byte[] photo(String id, int slot) {
        return repository.photo(id, slot).map(Base64.getDecoder()::decode)
            .orElseThrow(() -> new ApiException(404, "PHOTO_NOT_FOUND", "实拍照片不存在"));
    }
    public record ListingPage(List<ListingView> items, boolean more) {}

    public ListingPage myListings(String user, String status, int limit, int offset) {
        pagination(limit, offset);
        if (!Set.of("", "ON_SALE", "LOCKED", "SOLD", "WITHDRAWN").contains(status))
            throw new ApiException(400, "INVALID_LISTING_STATUS", "不支持该商品状态");
        return page(repository.ownedListings(user, status, limit + 1, offset), limit);
    }

    public ListingPage wishlist(String user, int limit, int offset) {
        pagination(limit, offset);
        return page(repository.wishlist(user, limit + 1, offset), limit);
    }

    public List<String> savedListingIds(String user, List<String> ids) {
        if (ids == null || ids.isEmpty()) return List.of();
        if (ids.size() > 100 || ids.stream().anyMatch(id -> id.isBlank() || id.length() > 64))
            throw new ApiException(400, "INVALID_LISTING_IDS", "商品编号无效或数量过多");
        return repository.savedListingIds(user, ids);
    }

    public void saveListing(String user, String id) {
        if (!repository.savedListingIds(user, List.of(id)).isEmpty()) return;
        var listing = requireListing(id);
        if (listing.sellerId().equals(user))
            throw new ApiException(400, "WISHLIST_OWN_LISTING", "你自己的商品已在「我的闲置」中");
        if (!listing.status().equals("ON_SALE"))
            throw new ApiException(409, "LISTING_UNAVAILABLE", "这件商品暂时不在售");
        try { repository.saveListing(user, id); }
        catch (DuplicateKeyException concurrentSave) {
            // A concurrent save already registered the same user and listing.
        }
    }

    public void removeSavedListing(String user, String id) { repository.removeSavedListing(user, id); }

    private ListingPage page(List<Listing> items, int limit) {
        return new ListingPage(items.stream().limit(limit).map(this::view).toList(), items.size() > limit);
    }

    public ListingView detail(String id) { return view(requireListing(id)); }
    public List<ListingView> search(String category, String keyword, int limit, int offset) {
        pagination(limit, offset);
        validateSearchCriteria(category, keyword);
        return repository.search(category, keyword.strip(), limit, offset).stream().map(this::view).toList();
    }
    public long countSearch(String category, String keyword) {
        validateSearchCriteria(category, keyword);
        return repository.countSearch(category, keyword.strip());
    }
    private void validateSearchCriteria(String category, String keyword) {
        if ((!category.isEmpty() && catalog.category(category).isEmpty()) || keyword.length() > 100)
            throw new ApiException(400, "INVALID_SEARCH", "品类须为 " + catalog.supportedCategoryIds("/") + "，关键字不超过 100 字");
    }
    public List<AiContracts.MarketCandidate> searchCandidates(AiContracts.MarketSearchRequest request) {
        var req = request == null ? new AiContracts.MarketSearchRequest(null, null, null, null) : request;
        String category = req.category() == null ? "" : req.category().strip();
        String keyword = req.keyword() == null ? "" : req.keyword().strip();
        Long maxPriceFen = req.maxPriceFen();
        int limit = req.limit() == null ? 10 : req.limit();
        if ((!category.isEmpty() && catalog.category(category).isEmpty()) || keyword.length() > 100)
            throw new ApiException(400, "INVALID_SEARCH", "品类须为 " + catalog.supportedCategoryIds("/") + "，关键字不超过 100 字");
        if (maxPriceFen != null && (maxPriceFen < 1 || maxPriceFen > 100_000_000L))
            throw new ApiException(400, "INVALID_SEARCH", "最高价格须为 1–100000000 的整数分");
        if (limit < 1)
            throw new ApiException(400, "INVALID_SEARCH", "limit 须在 1–15 之间");
        int boundedLimit = Math.min(limit, 15);
        var matchingSkuIds = catalog.matchingSkuIds(category, keyword);
        return repository.searchActive(category, keyword, maxPriceFen, matchingSkuIds, boundedLimit).stream()
            .map(this::toCandidate).toList();
    }
    public List<OrderView> myOrders(String user, int limit, int offset) {
        pagination(limit, offset); return repository.myOrders(user, limit, offset).stream().map(this::orderView).toList();
    }

    public OrderResult place(String buyer, String listingId, String key) {
        return place(buyer, listingId, key, null);
    }

    public OrderResult place(String buyer, String listingId, String key, Long expectedPriceFen) {
        if (listingId == null || listingId.isBlank() || listingId.length() > 64
            || key == null || !key.matches("[A-Za-z0-9._:-]{1,120}"))
            throw new ApiException(400, "INVALID_ORDER_REQUEST", "请提供商品 ID 与 1–120 位字母、数字或 ._:- 组成的 Idempotency-Key");
        // Replay must precede any listing status check, including after completion or cancellation.
        var existing = repository.byKey(buyer, key);
        if (existing.isPresent()) return replay(existing.get(), listingId);
        repository.listing(listingId).map(Listing::lockedOrderId).ifPresent(this::expire);
        try {
            return transaction.execute(status -> {
                var repeated = repository.byKey(buyer, key);
                if (repeated.isPresent()) return replay(repeated.get(), listingId);
                repository.lockListingForPurchase(listingId);
                var listing = requireListing(listingId);
                if (listing.sellerId().equals(buyer)) throw new ApiException(403, "SELF_PURCHASE", "不能购买自己发布的商品");
                if (expectedPriceFen != null && expectedPriceFen != listing.priceFen())
                    throw new ApiException(409, "PRICE_CHANGED", "卖家已调整售价，请查看新价格后重新下单");
                var orderId = UUID.randomUUID().toString();
                if (repository.lockListing(listingId, orderId) != 1) {
                    // A concurrent request may have committed while UPDATE waited for its row lock.
                    var concurrent = repository.byKey(buyer, key);
                    if (concurrent.isPresent()) return replay(concurrent.get(), listingId);
                    throw new ApiException(409, "LISTING_UNAVAILABLE", "商品已锁定或已售出");
                }
                repository.insertOrder(orderId, listing, buyer, key);
                return new OrderResult(true, orderView(repository.order(orderId).orElseThrow()));
            });
        } catch (DuplicateKeyException collision) {
            // The complete transaction has rolled back before reading the winner, so an unsuccessful insert cannot strand a lock.
            var winner = repository.byKey(buyer, key);
            if (winner.isPresent()) return replay(winner.get(), listingId);
            throw new ApiException(409, "ORDER_CONFLICT", "商品订单已发生变化，请刷新后重试");
        }
    }
    private OrderResult replay(Order existing, String listingId) {
        if (!existing.listingId().equals(listingId)) throw new ApiException(409, "IDEMPOTENCY_CONFLICT", "同一幂等键不能用于其他商品");
        return new OrderResult(false, orderView(existing));
    }

    public OrderView transition(String user, String orderId, boolean complete) {
        return transaction.execute(status -> {
            repository.lockForTransition(orderId);
            var order = repository.order(orderId).orElseThrow(() -> new ApiException(404, "ORDER_NOT_FOUND", "订单不存在"));
            if (complete ? !order.buyerId().equals(user) : !order.buyerId().equals(user) && !order.sellerId().equals(user))
                throw new ApiException(403, "FORBIDDEN", complete ? "仅买家可以确认成交" : "仅订单买卖双方可以取消");
            ensurePending(order);
            var listing = requireListing(order.listingId());
            if (!listing.status().equals("LOCKED") || !order.orderId().equals(listing.lockedOrderId()))
                throw new ApiException(409, "LOCK_MISMATCH", "商品当前锁定订单不匹配，操作已拒绝");
            if (repository.updateOrder(orderId, complete ? "COMPLETED" : "CANCELLED") != 1
                || repository.releaseOrSell(order.listingId(), orderId, complete) != 1)
                throw new ApiException(409, "ORDER_CONFLICT", "订单状态已变化");
            return orderView(repository.order(orderId).orElseThrow());
        });
    }
    private static void ensurePending(Order order) {
        if (!order.status().equals("PENDING") || order.overdue())
            throw new ApiException(409, "INVALID_ORDER_STATE", "订单已结束或已到期，请刷新订单");
    }

    public OrderView arrange(String user, String orderId, MeetupRequest request, boolean accept) {
        return transaction.execute(status -> {
            repository.lockForTransition(orderId);
            var order = repository.order(orderId).orElseThrow(() -> new ApiException(404, "ORDER_NOT_FOUND", "订单不存在"));
            if (!order.buyerId().equals(user) && !order.sellerId().equals(user))
                throw new ApiException(403, "FORBIDDEN", "仅买卖双方可以安排本订单的面交");
            ensurePending(order);
            if (request == null || request.version() == null || request.version() != order.meetupVersion())
                throw new ApiException(409, "MEETUP_UPDATED", "面交安排已更新，请刷新后再操作");
            if (accept) {
                if (order.meetupAt() == null || user.equals(order.meetupBy()) || !Instant.parse(order.meetupAt()).isAfter(Instant.now()))
                    throw new ApiException(409, "MEETUP_NOT_ACCEPTABLE", "请确认对方提出的、尚未过期的面交安排");
                repository.acceptMeetup(orderId);
            } else {
                String place = request.place() == null ? "" : request.place().strip();
                String note = request.note() == null ? "" : request.note().strip();
                if (request.at() == null || !request.at().isAfter(Instant.now())
                    || !request.at().isBefore(Instant.parse(order.expiresAt()))
                    || place.isBlank() || place.length() > 160 || note.length() > 240)
                    throw new ApiException(400, "INVALID_MEETUP", "请选择订单到期前的未来时间，填写地点和可选备注");
                repository.proposeMeetup(orderId, user, Timestamp.from(request.at()), place, note);
            }
            return orderView(repository.order(orderId).orElseThrow());
        });
    }

    @Scheduled(initialDelay = 30_000, fixedDelay = 30_000)
    public void expireOrders() {
        repository.overdueOrders().forEach(this::expire);
    }

    private void expire(String orderId) {
        transaction.executeWithoutResult(status -> {
            repository.lockForTransition(orderId);
            var order = repository.order(orderId);
            if (order.isPresent() && repository.expireOrder(orderId) == 1
                && repository.releaseOrSell(order.get().listingId(), orderId, false) != 1)
                throw new IllegalStateException("Expired order does not own listing lock");
        });
    }

    private Listing requireListing(String id) {
        return repository.listing(id).orElseThrow(() -> new ApiException(404, "LISTING_NOT_FOUND", "商品不存在"));
    }
    private void pagination(int limit, int offset) {
        if (limit < 1 || limit > 100 || offset < 0) throw new ApiException(400, "INVALID_PAGE", "limit 范围 1–100，offset 不能为负");
    }
    private String encode(Object value) {
        try { return json.writeValueAsString(value); } catch (JsonProcessingException impossible) { throw new IllegalStateException(impossible); }
    }
    private Object decode(String value) {
        try { return json.readValue(value, Object.class); } catch (JsonProcessingException corrupted) { throw new IllegalStateException("Invalid stored listing JSON", corrupted); }
    }
    private ListingView view(Listing l) {
        return new ListingView(l.id(), l.sellerId(), l.category(), l.skuId(), l.catalogVersion(), decode(l.optionIdsJson()), decode(l.optionLabelsJson()),
            l.title(), l.description(), l.priceFen(), l.status(), l.createdAt(), l.photoCount());
    }
    private OrderView orderView(Order o) {
        var meetup = o.meetupAt() == null ? null : new Meetup(o.meetupAt(), o.meetupPlace(), o.meetupNote(),
            o.meetupBy(), o.meetupVersion(), o.meetupConfirmed());
        return new OrderView(o.orderId(), o.listingId(), o.buyerId(), o.sellerId(), o.title(), o.priceFen(),
            o.status(), o.createdAt(), o.expiresAt(), o.expiredAt(), meetup);
    }
    private AiContracts.MarketCandidate toCandidate(Listing l) {
        JsonNode idsNode = parseJsonNode(l.optionIdsJson());
        JsonNode labelsNode = parseJsonNode(l.optionLabelsJson());
        var categoryObj = catalog.category(l.category()).orElse(null);
        String skuLabel = categoryObj == null ? l.skuId() : categoryObj.skus().stream()
            .filter(s -> s.id().equals(l.skuId())).map(Catalog.Sku::label).findFirst().orElse(l.skuId());

        String catPrefix = l.category() + ".";
        var conditionIds = extractOptionIds(idsNode, labelsNode, catPrefix + "condition");
        String conditionId = conditionIds.isEmpty() ? null : conditionIds.getFirst();
        String conditionLabel = conditionId == null ? "" : resolveOptionLabel(categoryObj, labelsNode, catPrefix + "condition", conditionId);

        var defectIds = extractOptionIds(idsNode, labelsNode, catPrefix + "defects");
        String defectGroup = facts.defectGroup(defectIds);
        var defectLabels = new ArrayList<String>();
        for (String id : defectIds) {
            if (id.endsWith(".none")) continue;
            String lbl = resolveOptionLabel(categoryObj, labelsNode, catPrefix + "defects", id);
            if (!lbl.isBlank() && !"未发现明显瑕疵".equals(lbl) && !defectLabels.contains(lbl)) {
                defectLabels.add(lbl);
            }
        }

        var accessoryIds = extractOptionIds(idsNode, labelsNode, catPrefix + "accessories");
        var accessoryLabels = new ArrayList<String>();
        for (String id : accessoryIds) {
            if (id.endsWith(".none")) continue;
            String lbl = resolveOptionLabel(categoryObj, labelsNode, catPrefix + "accessories", id);
            if (!lbl.isBlank() && !"无配件".equals(lbl) && !accessoryLabels.contains(lbl)) {
                accessoryLabels.add(lbl);
            }
        }

        var unknownLabels = new ArrayList<String>();
        if (categoryObj != null) {
            for (var field : categoryObj.fields()) {
                for (String id : extractOptionIds(idsNode, labelsNode, field.id())) {
                    String lbl = resolveOptionLabel(categoryObj, labelsNode, field.id(), id);
                    if (id.endsWith(".unknown") || lbl.contains("未知")) {
                        String entry = field.label() + "：" + lbl;
                        if (!unknownLabels.contains(entry)) unknownLabels.add(entry);
                    }
                }
            }
        } else if (labelsNode != null && labelsNode.isObject()) {
            labelsNode.fields().forEachRemaining(e -> {
                String fieldLabel = e.getValue().path("label").asText(e.getKey());
                for (var opt : e.getValue().path("options")) {
                    String id = opt.path("id").asText("");
                    String lbl = opt.path("label").asText("");
                    if (id.endsWith(".unknown") || lbl.contains("未知")) {
                        String entry = fieldLabel + "：" + lbl;
                        if (!unknownLabels.contains(entry)) unknownLabels.add(entry);
                    }
                }
            });
        }

        return new AiContracts.MarketCandidate(
            l.id(), l.category(), l.skuId(), skuLabel, l.title(), l.priceFen(),
            conditionId, conditionLabel, defectGroup,
            List.copyOf(defectLabels), List.copyOf(accessoryLabels), List.copyOf(unknownLabels),
            l.createdAt()
        );
    }
    private JsonNode parseJsonNode(String raw) {
        if (raw == null || raw.isBlank()) return json.createObjectNode();
        try { return json.readTree(raw); } catch (JsonProcessingException corrupted) { return json.createObjectNode(); }
    }
    private static List<String> extractOptionIds(JsonNode idsNode, JsonNode labelsNode, String fieldId) {
        var result = new ArrayList<String>();
        var arr = idsNode == null ? null : idsNode.path(fieldId);
        if (arr != null && arr.isArray()) {
            for (var item : arr) {
                String val = item.asText("").strip();
                if (!val.isEmpty() && !result.contains(val)) result.add(val);
            }
        }
        if (result.isEmpty() && labelsNode != null) {
            var opts = labelsNode.path(fieldId).path("options");
            if (opts.isArray()) {
                for (var opt : opts) {
                    String val = opt.path("id").asText("").strip();
                    if (!val.isEmpty() && !result.contains(val)) result.add(val);
                }
            }
        }
        return result;
    }
    private static String resolveOptionLabel(Catalog.Category categoryObj, JsonNode labelsNode, String fieldId, String optionId) {
        if (labelsNode != null) {
            var opts = labelsNode.path(fieldId).path("options");
            if (opts.isArray()) {
                for (var opt : opts) {
                    if (optionId.equals(opt.path("id").asText())) {
                        String lbl = opt.path("label").asText("").strip();
                        if (!lbl.isEmpty()) return lbl;
                    }
                }
            }
        }
        if (categoryObj != null) {
            for (var field : categoryObj.fields()) {
                if (field.id().equals(fieldId)) {
                    for (var opt : field.options()) {
                        if (opt.id().equals(optionId)) return opt.label();
                    }
                }
            }
        }
        return optionId;
    }
}
