package cn.edu.idle.trade;

import cn.edu.idle.common.SecurityConfig;
import cn.edu.idle.trade.catalog.*;
import cn.edu.idle.trade.market.*;
import cn.edu.idle.trade.quote.FactsService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import java.time.Instant;
import java.util.*;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.*;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.test.web.servlet.MockMvc;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class TradeHardeningTest {
    private static final String SECRET = "unit-test-only-secret-32-bytes-minimum-not-for-runtime";
    private static final String INTERNAL_TOKEN = "fixed-internal-test-token-32-bytes-minimum";

    @Autowired MockMvc http;
    @Autowired ObjectMapper json;
    @Autowired CatalogService catalog;
    @Autowired JdbcTemplate jdbc;

    private String token(String userId) {
        var key = new SecretKeySpec(SECRET.getBytes(java.nio.charset.StandardCharsets.UTF_8), "HmacSHA256");
        var encoder = new NimbusJwtEncoder(new ImmutableSecret<>(key));
        var now = Instant.now();
        return "Bearer " + encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(),
            JwtClaimsSet.builder().issuer(SecurityConfig.ISSUER).audience(List.of(SecurityConfig.AUDIENCE))
                .subject(userId).claim("username", "trade_test_user").issuedAt(now).expiresAt(now.plusSeconds(600)).build())).getTokenValue();
    }

    private void ensureH2TradeTables() {
        jdbc.execute("CREATE SCHEMA IF NOT EXISTS trade");
        jdbc.execute("CREATE TABLE IF NOT EXISTS trade.skus(id VARCHAR(100) PRIMARY KEY, category_id VARCHAR(32) NOT NULL)");
        jdbc.execute("CREATE TABLE IF NOT EXISTS trade.listings(id VARCHAR(64) PRIMARY KEY, seller_id VARCHAR(64) NOT NULL, sku_id VARCHAR(100) NOT NULL, catalog_version VARCHAR(40) NOT NULL, option_ids_json TEXT NOT NULL, option_labels_json TEXT NOT NULL, title VARCHAR(160) NOT NULL, description TEXT NOT NULL, price_fen BIGINT NOT NULL, status VARCHAR(20) NOT NULL DEFAULT 'ON_SALE', locked_order_id VARCHAR(64), withdrawn_at TIMESTAMP, created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP)");
        jdbc.execute("CREATE TABLE IF NOT EXISTS trade.listing_photos(listing_id VARCHAR(64), slot INTEGER, jpeg_base64 TEXT, PRIMARY KEY(listing_id,slot))");
        jdbc.execute("CREATE TABLE IF NOT EXISTS trade.orders(id VARCHAR(64) PRIMARY KEY, listing_id VARCHAR(64) NOT NULL, buyer_id VARCHAR(64) NOT NULL, idempotency_key VARCHAR(120) NOT NULL, price_fen BIGINT NOT NULL, status VARCHAR(20) NOT NULL, expires_at TIMESTAMP, expired_at TIMESTAMP, meetup_at TIMESTAMP, meetup_place VARCHAR(160), meetup_note VARCHAR(240), meetup_by VARCHAR(64), meetup_version INTEGER DEFAULT 0, meetup_confirmed BOOLEAN DEFAULT FALSE, listing_title VARCHAR(160), created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP)");
        jdbc.update("MERGE INTO trade.skus(id, category_id) KEY(id) VALUES ('phone.iphone17.8.256', 'phone')");
    }

    @Test void apiErrorsDoesNotInterceptNonCatalogControllers() throws Exception {
        String seller = UUID.randomUUID().toString();
        // MarketController malformed JSON must use ApiExceptionHandler (code + message), NOT catalog ApiErrors (errors array)
        http.perform(post("/api/trade/listings")
                .header("Authorization", token(seller))
                .contentType("application/json")
                .content("{broken"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_JSON"))
            .andExpect(jsonPath("$.message").isNotEmpty())
            .andExpect(jsonPath("$.errors").doesNotExist());

        // QuoteController malformed JSON must also use ApiExceptionHandler
        http.perform(post("/internal/quotes")
                .header("X-Internal-Token", INTERNAL_TOKEN)
                .contentType("application/json")
                .content("{broken"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_JSON"))
            .andExpect(jsonPath("$.message").isNotEmpty())
            .andExpect(jsonPath("$.errors").doesNotExist());

        // CatalogController still gets catalog-specific ApiErrors format
        http.perform(get("/api/trade/catalog"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("MISSING_CATEGORY"))
            .andExpect(jsonPath("$.errors[0].field").value("category"));

        http.perform(post("/api/trade/catalog/validate")
                .contentType("application/json")
                .content("{broken"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_JSON"))
            .andExpect(jsonPath("$.errors[0].field").value("$body"));
    }

    @Test void unauthorizedTradeRequestStillReturnsXRequestId() throws Exception {
        String requestId = UUID.randomUUID().toString();
        http.perform(get("/api/trade/orders").header("X-Request-Id", requestId))
            .andExpect(status().isUnauthorized())
            .andExpect(header().string("X-Request-Id", requestId))
            .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test void orderViewsHideIdempotencyKeyAndFormatUtcIso8601Timestamps() throws Exception {
        ensureH2TradeTables();
        String seller = UUID.randomUUID().toString();
        String buyer = UUID.randomUUID().toString();
        String listingId = UUID.randomUUID().toString();
        String orderId = UUID.randomUUID().toString();
        try {
            jdbc.update("INSERT INTO trade.listings(id,seller_id,sku_id,catalog_version,option_ids_json,option_labels_json,title,description,price_fen,status,locked_order_id) VALUES (?,?,?,?,?,?,?,?,?,'LOCKED',?)",
                listingId, seller, "phone.iphone17.8.256", catalog.version(), "{}", "{}", "Test UTC Listing", "Test Description", 120000L, orderId);
            jdbc.update("INSERT INTO trade.orders(id,listing_id,buyer_id,idempotency_key,price_fen,status) VALUES (?,?,?,?,?,'PENDING')",
                orderId, listingId, buyer, "buyer-secret-idem-key", 120000L);

            // Listing detail createdAt is UTC ISO-8601 with trailing Z
            var detailBody = http.perform(get("/api/trade/listings/" + listingId))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
            String listingCreatedAt = json.readTree(detailBody).path("createdAt").asText();
            assertTrue(listingCreatedAt.endsWith("Z"), "Expected UTC ISO-8601 ending with Z, got: " + listingCreatedAt);
            assertDoesNotThrow(() -> Instant.parse(listingCreatedAt));

            // Seller orders view hides idempotencyKey and exposes UTC ISO-8601 createdAt
            var sellerOrders = http.perform(get("/api/trade/orders").header("Authorization", token(seller)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].orderId").value(orderId))
                .andExpect(jsonPath("$.items[0].idempotencyKey").doesNotExist())
                .andReturn().getResponse().getContentAsString();
            String orderCreatedAt = json.readTree(sellerOrders).path("items").get(0).path("createdAt").asText();
            assertTrue(orderCreatedAt.endsWith("Z"), "Expected UTC ISO-8601 ending with Z, got: " + orderCreatedAt);
            assertDoesNotThrow(() -> Instant.parse(orderCreatedAt));

            // Seller cancel also hides idempotencyKey
            http.perform(post("/api/trade/orders/" + orderId + "/cancel").header("Authorization", token(seller)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.idempotencyKey").doesNotExist());
        } finally {
            jdbc.update("DELETE FROM trade.orders WHERE id=?", orderId);
            jdbc.update("DELETE FROM trade.listings WHERE id=?", listingId);
        }
    }

    @Test void emptyKeywordSearchOmitsLikePredicate() {
        JdbcTemplate mockJdbc = mock(JdbcTemplate.class);
        when(mockJdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenReturn(List.of());
        var repo = new MarketRepository(mockJdbc);

        repo.search("", "", 20, 0);
        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        var argsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(mockJdbc).query(sqlCaptor.capture(), any(RowMapper.class), argsCaptor.capture());
        assertFalse(sqlCaptor.getValue().contains("LIKE"), "Empty keyword must not emit LIKE clause: " + sqlCaptor.getValue());
        assertArrayEquals(new Object[]{20, 0}, argsCaptor.getValue());

        reset(mockJdbc);
        when(mockJdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenReturn(List.of());
        repo.search("phone", "iPhone_17", 10, 5);
        verify(mockJdbc).query(sqlCaptor.capture(), any(RowMapper.class), argsCaptor.capture());
        assertTrue(sqlCaptor.getValue().contains("LOWER(l.title) LIKE ? ESCAPE '!'"));
        assertArrayEquals(new Object[]{"phone", "%iphone!_17%", "%iphone!_17%", 10, 5}, argsCaptor.getValue());

        reset(mockJdbc);
        when(mockJdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(42L);
        assertEquals(42L, repo.countSearch("phone", "iPhone_17"));
        verify(mockJdbc).queryForObject(sqlCaptor.capture(), eq(Long.class), argsCaptor.capture());
        assertTrue(sqlCaptor.getValue().startsWith("SELECT COUNT(*) FROM trade.listings"));
        assertTrue(sqlCaptor.getValue().contains("LOWER(l.title) LIKE ? ESCAPE '!'"));
        assertArrayEquals(new Object[]{"phone", "%iphone!_17%", "%iphone!_17%"}, argsCaptor.getValue());
    }

    @Test void listingsSearchReturnsTotalAlongsidePaginatedItems() throws Exception {
        ensureH2TradeTables();
        String seller = UUID.randomUUID().toString();
        String id1 = UUID.randomUUID().toString();
        String id2 = UUID.randomUUID().toString();
        String id3 = UUID.randomUUID().toString();
        try {
            jdbc.update("INSERT INTO trade.listings(id,seller_id,sku_id,catalog_version,option_ids_json,option_labels_json,title,description,price_fen,status) VALUES (?,?,?,?,?,?,?,?,?,'ON_SALE')",
                id1, seller, "phone.iphone17.8.256", catalog.version(), "{}", "{}", "分页总数测试机A", "自用测试说明", 410000L);
            jdbc.update("INSERT INTO trade.listings(id,seller_id,sku_id,catalog_version,option_ids_json,option_labels_json,title,description,price_fen,status) VALUES (?,?,?,?,?,?,?,?,?,'ON_SALE')",
                id2, seller, "phone.iphone17.8.256", catalog.version(), "{}", "{}", "分页总数测试机B", "自用测试说明", 420000L);
            jdbc.update("INSERT INTO trade.listings(id,seller_id,sku_id,catalog_version,option_ids_json,option_labels_json,title,description,price_fen,status) VALUES (?,?,?,?,?,?,?,?,?,'SOLD')",
                id3, seller, "phone.iphone17.8.256", catalog.version(), "{}", "{}", "分页总数测试机C", "已售出不计入", 430000L);

            http.perform(get("/api/trade/listings").param("category", "phone").param("keyword", "分页总数测试机").param("limit", "1").param("offset", "0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.limit").value(1))
                .andExpect(jsonPath("$.offset").value(0));
        } finally {
            jdbc.update("DELETE FROM trade.listings WHERE id IN (?,?,?)", id1, id2, id3);
        }
    }

    @Test void factsServiceFailsFastWhenDefectOptionIsUnmapped() {
        var skuId = "phone.test.128";
        var brandField = new Catalog.Field("phone.brand", "品牌", "single", "configuration", true, List.of(skuId),
            List.of(new Catalog.Option("phone.brand.test", "Test", List.of(skuId))));
        var conditionField = new Catalog.Field("phone.condition", "成色", "single", "condition", true, List.of(skuId),
            List.of(new Catalog.Option("phone.condition.like_new", "近新", List.of(skuId))));
        var defectField = new Catalog.Field("phone.defects", "瑕疵", "multi", "condition", true, List.of(skuId),
            List.of(
                new Catalog.Option("phone.defects.none", "无瑕疵", List.of(skuId)),
                new Catalog.Option("phone.defects.unmapped_crack", "未映射裂纹", List.of(skuId))));
        var category = new Catalog.Category("phone", "手机", List.of(brandField, conditionField, defectField),
            List.of(new Catalog.Sku(skuId, "Test Phone", Map.of("phone.brand", "phone.brand.test"))),
            List.of());
        var badCatalog = new CatalogService(new Catalog("test-v1", "test", List.of(category)));

        var error = assertThrows(IllegalStateException.class, () -> new FactsService(badCatalog));
        assertTrue(error.getMessage().contains("unmapped_crack"));
    }
}
