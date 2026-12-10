package cn.edu.idle.trade.quote;

import cn.edu.idle.common.AiContracts.*;
import cn.edu.idle.common.SecurityConfig;
import cn.edu.idle.trade.catalog.CatalogService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.test.web.servlet.MockMvc;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest @AutoConfigureMockMvc
class QuoteApiTest {
    @Autowired MockMvc http; @Autowired ObjectMapper json; @Autowired CatalogService catalog; @Autowired JdbcTemplate jdbc;
    private static final String TOKEN="fixed-internal-test-token-32-bytes-minimum";
    private static final String SECRET="unit-test-only-secret-32-bytes-minimum-not-for-runtime";

    private String bearer() {
        var key = new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        var encoder = new NimbusJwtEncoder(new ImmutableSecret<>(key));
        var now = Instant.now();
        return "Bearer " + encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(),
            JwtClaimsSet.builder().issuer(SecurityConfig.ISSUER).audience(List.of(SecurityConfig.AUDIENCE))
                .subject(UUID.randomUUID().toString()).claim("username", "quote_api_user")
                .issuedAt(now).expiresAt(now.plusSeconds(600)).build())).getTokenValue();
    }

    private void ensureH2ListingsTable() {
        jdbc.execute("CREATE SCHEMA IF NOT EXISTS trade");
        jdbc.execute("CREATE TABLE IF NOT EXISTS trade.listings(id VARCHAR(64) PRIMARY KEY, seller_id VARCHAR(64) NOT NULL, sku_id VARCHAR(100) NOT NULL, catalog_version VARCHAR(40) NOT NULL, option_ids_json TEXT NOT NULL, option_labels_json TEXT NOT NULL, title VARCHAR(160) NOT NULL, description TEXT NOT NULL, price_fen BIGINT NOT NULL, status VARCHAR(20) NOT NULL DEFAULT 'ON_SALE', locked_order_id VARCHAR(64), withdrawn_at TIMESTAMP, created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP)");
        jdbc.execute("CREATE TABLE IF NOT EXISTS trade.listing_photos(listing_id VARCHAR(64), slot INTEGER, jpeg_base64 TEXT, PRIMARY KEY(listing_id,slot))");
    }

    private Map<String, List<String>> phoneSelections() {
        var c = catalog.category("phone").orElseThrow();
        var sku = c.skus().getFirst();
        var sel = new LinkedHashMap<String, List<String>>();
        for (var f : c.fields()) {
            sel.put(f.id(), List.of(f.kind().equals("configuration") ? sku.configuration().get(f.id()) : f.options().getFirst().id()));
        }
        sel.put("phone.repair", List.of("phone.repair.unknown"));
        sel.put("phone.defects", List.of("phone.defects.frame_dent"));
        sel.put("phone.accessories", List.of("phone.accessories.cable"));
        return sel;
    }

    @Test void packagedSamplesReloadIdempotentlyAndRequireInternalToken() throws Exception {
        http.perform(get("/internal/samples")).andExpect(status().isUnauthorized());
        http.perform(post("/internal/samples/reload").header("X-Internal-Token","wrong")).andExpect(status().isUnauthorized());
        var before = http.perform(get("/internal/samples").header("X-Internal-Token",TOKEN))
            .andExpect(status().isOk()).andExpect(jsonPath("$.count").value(3594)).andReturn().getResponse().getContentAsString();
        for (int i=0; i<2; i++) {
            var after = http.perform(post("/internal/samples/reload").header("X-Internal-Token",TOKEN))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            assertEquals(json.readTree(before),json.readTree(after));
        }
    }
    @Test void internalIsProtectedAndQuoteIsReadOnly() throws Exception {
        var body = json.writeValueAsBytes(new Match(catalog.version(),"phone","phone.iphone17.8.256","phone.condition.like_new","NONE"));
        http.perform(post("/internal/quotes").contentType("application/json").content(body)).andExpect(status().isUnauthorized());
        http.perform(post("/internal/quotes").header("X-Internal-Token","wrong").contentType("application/json").content(body)).andExpect(status().isUnauthorized());
        http.perform(post("/internal/quotes").header("X-Internal-Token",TOKEN).contentType("application/json").content(body))
            .andExpect(status().isOk()).andExpect(jsonPath("$.count").value(5)).andExpect(jsonPath("$.medianFen").value(460000))
            .andExpect(jsonPath("$.q25Fen").value(450000)).andExpect(jsonPath("$.q75Fen").value(470000)).andExpect(jsonPath("$.source").value("SIMULATED"));
        var padBody = json.writeValueAsBytes(new Match(catalog.version(),"pad","pad.ipad_pro_11_m5.12.256.wifi","pad.condition.like_new","NONE"));
        http.perform(post("/internal/quotes").header("X-Internal-Token",TOKEN).contentType("application/json").content(padBody))
            .andExpect(status().isOk()).andExpect(jsonPath("$.count").value(5)).andExpect(jsonPath("$.medianFen").value(640000))
            .andExpect(jsonPath("$.q25Fen").value(630000)).andExpect(jsonPath("$.q75Fen").value(650000)).andExpect(jsonPath("$.source").value("SIMULATED"));
        http.perform(put("/internal/quotes").header("X-Internal-Token",TOKEN).contentType("application/json").content(body)).andExpect(status().isMethodNotAllowed());
    }
    @Test void validatesAllMatchingConditions() throws Exception {
        var body = json.writeValueAsBytes(new Match(catalog.version(),"phone","laptop.air_m5.16.512","phone.condition.like_new","NONE"));
        http.perform(post("/internal/quotes").header("X-Internal-Token",TOKEN).contentType("application/json").content(body)).andExpect(status().isUnprocessableEntity());
        http.perform(post("/internal/quotes/factors").header("X-Internal-Token",TOKEN).contentType("application/json").content(body)).andExpect(status().isUnprocessableEntity());
        http.perform(post("/internal/market/comp").header("X-Internal-Token",TOKEN).contentType("application/json").content(body)).andExpect(status().isUnprocessableEntity());
        http.perform(post("/internal/facts").header("X-Internal-Token",TOKEN).contentType("application/json").content("{\"category\":\"phone\"}"))
            .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.valid").value(false)).andExpect(jsonPath("$.errors[0].allowedValues").isNotEmpty());
        http.perform(post("/api/trade/quotes").contentType("application/json").content("{}")).andExpect(status().isUnauthorized());
        http.perform(post("/api/trade/drafts/audit").contentType("application/json").content("{}")).andExpect(status().isUnauthorized());
    }

    @Test void internalPriceFactorsAndMarketCompRequireTokenAndReturnAccurateAggregates() throws Exception {
        ensureH2ListingsTable();
        var match = new Match(catalog.version(), "phone", "phone.iphone17.8.256", "phone.condition.like_new", "STRUCTURAL");
        var body = json.writeValueAsBytes(match);

        http.perform(post("/internal/quotes/factors").contentType("application/json").content(body)).andExpect(status().isUnauthorized());
        http.perform(post("/internal/market/comp").contentType("application/json").content(body)).andExpect(status().isUnauthorized());

        http.perform(post("/internal/quotes/factors").header("X-Internal-Token", TOKEN).contentType("application/json").content(body))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.baselineMedianFen").value(460000))
            .andExpect(jsonPath("$.conditionLadder.length()").value(3))
            .andExpect(jsonPath("$.defectLadder.length()").value(4))
            .andExpect(jsonPath("$.defectLadder[0].deltaFen").value(0))
            .andExpect(jsonPath("$.defectLadder[2].key").value("STRUCTURAL"))
            .andExpect(jsonPath("$.defectLadder[2].deltaFen").value(-40000));

        // Empty market comp returns 0 and null prices
        jdbc.update("DELETE FROM trade.listings WHERE sku_id=?", "phone.iphone17.8.256");
        http.perform(post("/internal/market/comp").header("X-Internal-Token", TOKEN).contentType("application/json").content(body))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.activeCount").value(0))
            .andExpect(jsonPath("$.minPriceFen").doesNotExist())
            .andExpect(jsonPath("$.medianPriceFen").doesNotExist())
            .andExpect(jsonPath("$.maxPriceFen").doesNotExist());

        // Insert 3 ON_SALE listings + 1 LOCKED + 1 SOLD (only ON_SALE counted, no seller PII returned)
        String id1 = UUID.randomUUID().toString(), id2 = UUID.randomUUID().toString(), id3 = UUID.randomUUID().toString();
        String locked = UUID.randomUUID().toString(), sold = UUID.randomUUID().toString();
        try {
            for (var row : List.of(
                new Object[]{id1, "seller-secret-1", 415000L, "ON_SALE"},
                new Object[]{id2, "seller-secret-2", 425000L, "ON_SALE"},
                new Object[]{id3, "seller-secret-3", 445000L, "ON_SALE"},
                new Object[]{locked, "seller-secret-4", 100000L, "LOCKED"},
                new Object[]{sold, "seller-secret-5", 900000L, "SOLD"}
            )) {
                jdbc.update("INSERT INTO trade.listings(id,seller_id,sku_id,catalog_version,option_ids_json,option_labels_json,title,description,price_fen,status) VALUES (?,?,?,?,?,?,?,?,?,?)",
                    row[0], row[1], "phone.iphone17.8.256", catalog.version(), "{}", "{}", "Test", "Desc", row[2], row[3]);
            }
            var compResp = http.perform(post("/internal/market/comp").header("X-Internal-Token", TOKEN).contentType("application/json").content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.activeCount").value(3))
                .andExpect(jsonPath("$.minPriceFen").value(415000))
                .andExpect(jsonPath("$.medianPriceFen").value(425000))
                .andExpect(jsonPath("$.maxPriceFen").value(445000))
                .andReturn().getResponse().getContentAsString();
            assertFalse(compResp.contains("seller-secret"));
        } finally {
            for (var id : List.of(id1, id2, id3, locked, sold)) {
                jdbc.update("DELETE FROM trade.listings WHERE id=?", id);
            }
        }
    }

    @Test void fallbackTemplateQuoteAndAuditSupportStylesFactorsAndDeterministicRules() throws Exception {
        ensureH2ListingsTable();
        String jwt = bearer();
        var selections = phoneSelections();

        // Styled template fallback (sincere + default omitted + invalid 400)
        var sincereReq = new DraftRequest("phone", catalog.version(), "phone.iphone17.8.256", selections, "sincere");
        http.perform(post("/api/trade/drafts/template").header("Authorization", jwt).contentType("application/json").content(json.writeValueAsBytes(sincereReq)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.generationSource").value("TEMPLATE"))
            .andExpect(jsonPath("$.style").value("sincere"))
            .andExpect(jsonPath("$.auditHints").isArray());

        var badStyleReq = new DraftRequest("phone", catalog.version(), "phone.iphone17.8.256", selections, "hype");
        http.perform(post("/api/trade/drafts/template").header("Authorization", jwt).contentType("application/json").content(json.writeValueAsBytes(badStyleReq)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_STYLE"));

        // Fallback quote populates strategy, factors, marketComp, trace and preserves SIMULATED source
        var quoteReq = new Selection("phone", catalog.version(), "phone.iphone17.8.256", selections);
        var quoteJson = http.perform(post("/api/trade/quotes").header("Authorization", jwt).contentType("application/json").content(json.writeValueAsBytes(quoteReq)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.generationSource").value("STATISTICS"))
            .andExpect(jsonPath("$.reason").value("AI_UNAVAILABLE"))
            .andExpect(jsonPath("$.quote.source").value("SIMULATED"))
            .andExpect(jsonPath("$.quote.medianFen").value(420000))
            .andExpect(jsonPath("$.strategy.quickSellFen").value(410000))
            .andExpect(jsonPath("$.strategy.balancedFen").value(420000))
            .andExpect(jsonPath("$.strategy.patientFen").value(430000))
            .andExpect(jsonPath("$.factors.baselineMedianFen").value(460000))
            .andExpect(jsonPath("$.marketComp.skuId").value("phone.iphone17.8.256"))
            .andExpect(jsonPath("$.trace.length()").value(3))
            .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(json.readTree(quoteJson).path("explanation").asText().contains("中位价"));

        // Audit fallback catches contradictory copy, missing defect, fabricated accessory, and >30% price deviation
        var riskyAudit = new AuditRequest("phone", catalog.version(), "phone.iphone17.8.256", selections,
            "iPhone 17 全新无瑕转让", "自用机绝对无修、无维修记录，外观完美，送原装充电头。", 650000L);
        var riskyResp = http.perform(post("/api/trade/drafts/audit").header("Authorization", jwt).contentType("application/json").content(json.writeValueAsBytes(riskyAudit)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.passed").value(false))
            .andExpect(jsonPath("$.generationSource").value("RULES"))
            .andExpect(jsonPath("$.reason").value("AI_UNAVAILABLE"))
            .andExpect(jsonPath("$.trace.length()").value(2))
            .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        var riskyItems = json.readTree(riskyResp).path("items");
        assertTrue(riskyResp.contains("边框磕碰"));
        assertTrue(riskyResp.contains("充电头"));
        assertTrue(riskyResp.contains("30%"));
        assertTrue(riskyItems.size() >= 4);

        // Clean compliant listing passes audit
        var cleanAudit = new AuditRequest("phone", catalog.version(), "phone.iphone17.8.256", selections,
            "iPhone 17 8GB/256GB 闲置转让",
            "个人自用 iPhone 17，近新成色，边框磕碰已如实说明，附带数据线，维修情况未知，支持同城当面验机交付。",
            420000L);
        http.perform(post("/api/trade/drafts/audit").header("Authorization", jwt).contentType("application/json").content(json.writeValueAsBytes(cleanAudit)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.passed").value(true))
            .andExpect(jsonPath("$.generationSource").value("RULES"));
    }

    @Test void internalCatalogSummaryAndMarketSearchRequireTokenAndReturnSafeActiveCandidates() throws Exception {
        ensureH2ListingsTable();
        jdbc.execute("CREATE TABLE IF NOT EXISTS trade.skus(id VARCHAR(100) PRIMARY KEY, category_id VARCHAR(32) NOT NULL)");
        jdbc.update("MERGE INTO trade.skus(id, category_id) KEY(id) VALUES ('phone.iphone17.8.256', 'phone')");
        jdbc.update("MERGE INTO trade.skus(id, category_id) KEY(id) VALUES ('laptop.air_m5.16.512', 'laptop')");
        jdbc.update("MERGE INTO trade.skus(id, category_id) KEY(id) VALUES ('pad.ipad_pro_11_m5.12.256.wifi', 'pad')");

        // 1. Auth checks
        http.perform(get("/internal/catalog/summary")).andExpect(status().isUnauthorized());
        http.perform(get("/internal/catalog/summary").header("X-Internal-Token", "wrong")).andExpect(status().isUnauthorized());
        http.perform(post("/internal/market/search").contentType("application/json").content("{}")).andExpect(status().isUnauthorized());
        http.perform(post("/internal/market/search").header("X-Internal-Token", "wrong").contentType("application/json").content("{}")).andExpect(status().isUnauthorized());

        // 2. Catalog summary
        http.perform(get("/internal/catalog/summary").header("X-Internal-Token", TOKEN))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.version").value(catalog.version()))
            .andExpect(jsonPath("$.categories.length()").value(3))
            .andExpect(jsonPath("$.categories[0].id").value("phone"))
            .andExpect(jsonPath("$.categories[0].skuCount").value(26))
            .andExpect(jsonPath("$.categories[1].id").value("laptop"))
            .andExpect(jsonPath("$.categories[1].skuCount").value(22))
            .andExpect(jsonPath("$.categories[2].id").value("pad"))
            .andExpect(jsonPath("$.categories[2].skuCount").value(12));

        // 3. Seed active + locked + sold listings and verify filtering + safe projection
        String idPhone = UUID.randomUUID().toString();
        String idPhoneLocked = UUID.randomUUID().toString();
        String idLaptop = UUID.randomUUID().toString();
        String idPadSold = UUID.randomUUID().toString();
        String phoneOpts = json.writeValueAsString(phoneSelections());
        String laptopOpts = json.writeValueAsString(Map.of(
            "laptop.condition", List.of("laptop.condition.like_new"),
            "laptop.defects", List.of("laptop.defects.none"),
            "laptop.accessories", List.of("laptop.accessories.none"),
            "laptop.endurance", List.of("laptop.endurance.unknown")
        ));
        try {
            jdbc.update("INSERT INTO trade.listings(id,seller_id,sku_id,catalog_version,option_ids_json,option_labels_json,title,description,price_fen,status) VALUES (?,?,?,?,?,?,?,?,?,?)",
                idPhone, "secret-seller-phone", "phone.iphone17.8.256", catalog.version(), phoneOpts, "{}", "iPhone 17 诚心出", "自用无压力", 398000L, "ON_SALE");
            jdbc.update("INSERT INTO trade.listings(id,seller_id,sku_id,catalog_version,option_ids_json,option_labels_json,title,description,price_fen,status,locked_order_id) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                idPhoneLocked, "secret-seller-locked", "phone.iphone17.8.256", catalog.version(), phoneOpts, "{}", "已锁单手机", "不应出现", 350000L, "LOCKED", "order-lock-secret");
            jdbc.update("INSERT INTO trade.listings(id,seller_id,sku_id,catalog_version,option_ids_json,option_labels_json,title,description,price_fen,status) VALUES (?,?,?,?,?,?,?,?,?,?)",
                idLaptop, "secret-seller-laptop", "laptop.air_m5.16.512", catalog.version(), laptopOpts, "{}", "自用轻薄本", "日常写代码很舒服", 680000L, "ON_SALE");
            jdbc.update("INSERT INTO trade.listings(id,seller_id,sku_id,catalog_version,option_ids_json,option_labels_json,title,description,price_fen,status) VALUES (?,?,?,?,?,?,?,?,?,?)",
                idPadSold, "secret-seller-pad", "pad.ipad_pro_11_m5.12.256.wifi", catalog.version(), "{}", "{}", "已售平板", "已售出", 550000L, "SOLD");

            // Search phones under 4500 yuan
            var phoneReq = json.writeValueAsBytes(new MarketSearchRequest("phone", "Apple", 450000L, 10));
            var phoneBody = http.perform(post("/internal/market/search").header("X-Internal-Token", TOKEN).contentType("application/json").content(phoneReq))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].listingId").value(idPhone))
                .andExpect(jsonPath("$[0].category").value("phone"))
                .andExpect(jsonPath("$[0].skuLabel").value("iPhone 17 · 8 GB / 256 GB"))
                .andExpect(jsonPath("$[0].conditionId").value("phone.condition.like_new"))
                .andExpect(jsonPath("$[0].conditionLabel").value("近新"))
                .andExpect(jsonPath("$[0].defectGroup").value("STRUCTURAL"))
                .andExpect(jsonPath("$[0].defectLabels[0]").value("边框磕碰"))
                .andExpect(jsonPath("$[0].accessoryLabels[0]").value("数据线"))
                .andExpect(jsonPath("$[0].unknownLabels[0]").value("维修情况：未知"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
            assertFalse(phoneBody.contains("secret-seller"), "Candidate must not leak sellerId");
            assertFalse(phoneBody.contains("order-lock-secret"), "Candidate must not leak lockedOrderId");

            // Search laptop by SKU/catalog brand ("MacBook") even though title says "自用轻薄本"
            var laptopReq = json.writeValueAsBytes(new MarketSearchRequest("laptop", "MacBook", 700000L, 25));
            http.perform(post("/internal/market/search").header("X-Internal-Token", TOKEN).contentType("application/json").content(laptopReq))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].listingId").value(idLaptop))
                .andExpect(jsonPath("$[0].defectGroup").value("NONE"))
                .andExpect(jsonPath("$[0].defectLabels").isEmpty())
                .andExpect(jsonPath("$[0].accessoryLabels").isEmpty())
                .andExpect(jsonPath("$[0].unknownLabels[0]").value("续航分档：未知 / 未检测"));

            // Invalid limit or category returns 400
            http.perform(post("/internal/market/search").header("X-Internal-Token", TOKEN).contentType("application/json")
                .content(json.writeValueAsBytes(new MarketSearchRequest("camera", null, null, 5))))
                .andExpect(status().isBadRequest());
            http.perform(post("/internal/market/search").header("X-Internal-Token", TOKEN).contentType("application/json")
                .content(json.writeValueAsBytes(new MarketSearchRequest(null, null, null, 0))))
                .andExpect(status().isBadRequest());
        } finally {
            for (var id : List.of(idPhone, idPhoneLocked, idLaptop, idPadSold)) {
                jdbc.update("DELETE FROM trade.listings WHERE id=?", id);
            }
        }
    }
}
