package cn.edu.idle.trade;

import cn.edu.idle.common.SecurityConfig;
import cn.edu.idle.trade.catalog.*;
import cn.edu.idle.trade.market.*;
import com.fasterxml.jackson.databind.*;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

// Actual openGauss, production JDBC accounts, migrations and transaction manager; no H2 for order acceptance.
@SpringBootTest(properties = {
    "spring.datasource.url=${DB_JDBC_BASE:jdbc:opengauss://127.0.0.1:15432/postgres}?currentSchema=trade&sslmode=disable&connectTimeout=5&socketTimeout=15",
    "spring.datasource.username=trade_app", "spring.datasource.password=${TRADE_DB_PASSWORD}",
    "spring.datasource.driver-class-name=org.opengauss.Driver", "auth.identity-base-url="
})
@AutoConfigureMockMvc
class TradingIT {
    @Autowired MockMvc http;
    @Autowired ObjectMapper json;
    @Autowired CatalogService catalog;
    @Autowired JdbcTemplate jdbc;
    @Autowired MarketService service;
    @MockitoSpyBean MarketRepository repository;
    private final List<String> listings = new ArrayList<>();
    private String seller, buyerA, buyerB;
    @BeforeEach void users() { seller = UUID.randomUUID().toString(); buyerA = UUID.randomUUID().toString(); buyerB = UUID.randomUUID().toString(); }
    @AfterEach void cleanup() {
        reset(repository);
        for (var id : listings) { jdbc.update("DELETE FROM trade.orders WHERE listing_id=?", id); jdbc.update("DELETE FROM trade.listings WHERE id=?", id); }
    }
    private String token(String id) {
        var secret = new SecretKeySpec("unit-test-only-secret-32-bytes-minimum-not-for-runtime".getBytes(java.nio.charset.StandardCharsets.UTF_8), "HmacSHA256");
        var encoder = new NimbusJwtEncoder(new ImmutableSecret<>(secret));
        var now = Instant.now();
        return "Bearer " + encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), JwtClaimsSet.builder()
            .issuer(SecurityConfig.ISSUER).audience(List.of(SecurityConfig.AUDIENCE)).subject(id).claim("username", "integration_user")
            .issuedAt(now).expiresAt(now.plusSeconds(600)).build())).getTokenValue();
    }
    private Map<String, Object> payload(String categoryId) {
        var c = catalog.category(categoryId).orElseThrow(); var sku = c.skus().getFirst();
        var selections = new LinkedHashMap<String, List<String>>();
        for (var f : c.fields()) selections.put(f.id(), List.of(f.kind().equals("configuration") ? sku.configuration().get(f.id()) : f.options().getFirst().id()));
        var body = new LinkedHashMap<String, Object>();
        body.put("category", categoryId); body.put("catalogVersion", catalog.version()); body.put("skuId", sku.id()); body.put("selections", selections);
        body.put("title", "IT_" + UUID.randomUUID() + "二手设备"); body.put("description", "真实数据库事务验收"); body.put("priceFen", 123456);
        return body;
    }
    private JsonNode data(MvcResult result) throws Exception { return json.readTree(result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)); }
    private String publish(String category) throws Exception {
        var result = http.perform(post("/api/trade/listings").header("Authorization", token(seller)).contentType("application/json").content(json.writeValueAsBytes(payload(category))))
            .andExpect(status().isCreated()).andReturn();
        var id = data(result).get("listingId").asText(); listings.add(id); return id;
    }
    private MvcResult place(String buyer, String listing, String key) throws Exception {
        return http.perform(post("/api/trade/orders").header("Authorization", token(buyer)).header("Idempotency-Key", key)
            .contentType("application/json").content(json.writeValueAsBytes(Map.of("listingId", listing)))).andReturn();
    }
    private String orderId(MvcResult result, int status) throws Exception {
        assertEquals(status, result.getResponse().getStatus(), result.getResponse().getContentAsString()); return data(result).get("orderId").asText();
    }
    private ResultActions transition(String user, String orderId, String action) throws Exception {
        return http.perform(post("/api/trade/orders/" + orderId + "/" + action).header("Authorization", token(user)));
    }
    private String listingState(String id) { return jdbc.queryForObject("SELECT status FROM trade.listings WHERE id=?", String.class, id); }
    private void activeCount(String id, int expected) {
        assertEquals(expected, jdbc.queryForObject("SELECT COUNT(*) FROM trade.orders WHERE listing_id=? AND status IN ('PENDING','COMPLETED')", Integer.class, id));
    }

    @Test void first201Replay200SameOrderAndSameKeyDifferentListing409() throws Exception {
        var phone = publish("phone"); var laptop = publish("laptop");
        var order = orderId(place(buyerA, phone, "same-key"), 201);
        assertEquals(order, orderId(place(buyerA, phone, "same-key"), 200));
        assertEquals(409, place(buyerA, laptop, "same-key").getResponse().getStatus());
        assertEquals("ON_SALE", listingState(laptop)); activeCount(phone, 1);
    }
    @Test void otherBuyerCannotBuyLockedAndSellerCannotBuyOwnListing() throws Exception {
        var id = publish("phone");
        assertEquals(403, place(seller, id, "self").getResponse().getStatus());
        orderId(place(buyerA, id, "a"), 201);
        assertEquals(409, place(buyerB, id, "b").getResponse().getStatus()); activeCount(id, 1);
    }
    @Test void cancelRetainsHistoryThenOtherBuyerGetsNewOrderAndOldRetryCannotRelock() throws Exception {
        var id = publish("laptop"); var old = orderId(place(buyerA, id, "cancel-key"), 201);
        transition(buyerA, old, "cancel").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));
        assertEquals("ON_SALE", listingState(id));
        var fresh = orderId(place(buyerB, id, "cancel-key"), 201); assertNotEquals(old, fresh);
        assertEquals(old, orderId(place(buyerA, id, "cancel-key"), 200));
        transition(buyerA, old, "complete").andExpect(status().isConflict());
        transition(buyerA, old, "cancel").andExpect(status().isConflict());
        assertEquals(fresh, jdbc.queryForObject("SELECT locked_order_id FROM trade.listings WHERE id=?", String.class, id));
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM trade.orders WHERE listing_id=?", Integer.class, id)); activeCount(id, 1);
    }
    @Test void completedOrderRejectsEveryFurtherTransitionButReplayStillWorks() throws Exception {
        var id = publish("phone"); var order = orderId(place(buyerA, id, "completed-key"), 201);
        transition(buyerA, order, "complete").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"));
        assertEquals("SOLD", listingState(id));
        transition(buyerA, order, "complete").andExpect(status().isConflict());
        transition(buyerA, order, "cancel").andExpect(status().isConflict());
        transition(seller, order, "cancel").andExpect(status().isConflict());
        assertEquals(order, orderId(place(buyerA, id, "completed-key"), 200));
        assertEquals(409, place(buyerB, id, "new-key").getResponse().getStatus()); activeCount(id, 1);
    }
    @Test void permissionsMyOrdersAndSellerCancellation() throws Exception {
        var id = publish("phone"); var order = orderId(place(buyerA, id, "permission"), 201);
        transition(buyerB, order, "cancel").andExpect(status().isForbidden());
        transition(buyerB, order, "complete").andExpect(status().isForbidden());
        transition(seller, order, "complete").andExpect(status().isForbidden());
        http.perform(get("/api/trade/orders").header("Authorization", token(buyerB))).andExpect(jsonPath("$.items").isEmpty());
        for (var user : List.of(seller, buyerA)) http.perform(get("/api/trade/orders").header("Authorization", token(user)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].orderId").value(order));
        transition(seller, order, "cancel").andExpect(status().isOk()); assertEquals("ON_SALE", listingState(id));
    }
    @Test void refusesWrongCurrentLockWithoutChangingEitherRow() throws Exception {
        var id = publish("phone"); var order = orderId(place(buyerA, id, "wrong-lock"), 201);
        jdbc.update("UPDATE trade.listings SET locked_order_id=? WHERE id=?", UUID.randomUUID().toString(), id);
        transition(buyerA, order, "cancel").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("LOCK_MISMATCH"));
        transition(buyerA, order, "complete").andExpect(status().isConflict());
        assertEquals("PENDING", jdbc.queryForObject("SELECT status FROM trade.orders WHERE id=?", String.class, order));
    }
    @Test void failedInsertRollsBackListingLock() throws Exception {
        var id = publish("phone");
        doThrow(new DataIntegrityViolationException("forced insert failure")).when(repository).insertOrder(anyString(), any(), anyString(), anyString());
        assertThrows(DataIntegrityViolationException.class, () -> service.place(buyerA, id, "rollback"));
        assertEquals("ON_SALE", listingState(id));
        assertNull(jdbc.queryForObject("SELECT locked_order_id FROM trade.listings WHERE id=?", String.class, id)); activeCount(id, 0);
    }
    @Test void failedReleaseRollsBackOrderTransition() throws Exception {
        var id = publish("phone"); var order = orderId(place(buyerA, id, "release-rollback"), 201);
        doReturn(0).when(repository).releaseOrSell(id, order, false);
        transition(buyerA, order, "cancel").andExpect(status().isConflict());
        assertEquals("PENDING", jdbc.queryForObject("SELECT status FROM trade.orders WHERE id=?", String.class, order)); assertEquals("LOCKED", listingState(id));
    }

    private List<MvcResult> concurrently(List<Callable<MvcResult>> requests) throws Exception {
        try (var pool = Executors.newFixedThreadPool(requests.size())) {
            var ready = new CountDownLatch(requests.size()); var start = new CountDownLatch(1);
            var futures = requests.stream().map(request -> pool.submit(() -> { ready.countDown(); assertTrue(start.await(10, TimeUnit.SECONDS)); return request.call(); })).toList();
            assertTrue(ready.await(10, TimeUnit.SECONDS)); start.countDown();
            var results = new ArrayList<MvcResult>(); for (var future : futures) results.add(future.get(30, TimeUnit.SECONDS)); return results;
        }
    }
    @Test void concurrentSameKeyCreatesExactlyOneAndAllOthersReplay() throws Exception {
        var id = publish("phone");
        var tasks = new ArrayList<Callable<MvcResult>>(); for (int i=0; i<8; i++) tasks.add(() -> place(buyerA, id, "concurrent-same-key"));
        var results = concurrently(tasks); var ids = new HashSet<String>(); int created = 0;
        for (var result : results) { int status = result.getResponse().getStatus(); assertTrue(status == 200 || status == 201, result.getResponse().getContentAsString()); if (status == 201) created++; ids.add(data(result).get("orderId").asText()); }
        assertEquals(1, created); assertEquals(1, ids.size()); activeCount(id, 1);
    }
    @Test void concurrentBuyersProduceOneWinner() throws Exception {
        var id = publish("phone");
        var results = concurrently(List.of(() -> place(buyerA, id, "race-a"), () -> place(buyerB, id, "race-b")));
        assertEquals(List.of(201,409), results.stream().map(r -> r.getResponse().getStatus()).sorted().toList()); activeCount(id, 1);
    }
    @Test void concurrentSameKeyDifferentListingsRollsBackLoser() throws Exception {
        var phone = publish("phone"); var laptop = publish("laptop");
        var results = concurrently(List.of(() -> place(buyerA, phone, "different-race"), () -> place(buyerA, laptop, "different-race")));
        assertEquals(List.of(201,409), results.stream().map(r -> r.getResponse().getStatus()).sorted().toList());
        assertEquals(1, List.of(phone, laptop).stream().filter(id -> listingState(id).equals("ON_SALE")).count());
    }
    @Test void concurrentCompleteCancelOnlyOneTransitionCommits() throws Exception {
        var id = publish("phone"); var order = orderId(place(buyerA, id, "transition-race"), 201);
        var results = concurrently(List.of(() -> transition(buyerA, order, "complete").andReturn(), () -> transition(buyerA, order, "cancel").andReturn()));
        assertEquals(List.of(200,409), results.stream().map(r -> r.getResponse().getStatus()).sorted().toList());
        var state = jdbc.queryForObject("SELECT status FROM trade.orders WHERE id=?", String.class, order);
        assertEquals(state.equals("COMPLETED") ? "SOLD" : "ON_SALE", listingState(id));
    }
    @Test void publishSnapshotsAndSearchOnlyOnSale() throws Exception {
        var id = publish("phone");
        http.perform(get("/api/trade/listings/" + id)).andExpect(status().isOk()).andExpect(jsonPath("$.sellerId").value(seller))
            .andExpect(jsonPath("$.optionLabels['phone.brand'].options[0].label").value("Apple")).andExpect(jsonPath("$.selections['phone.brand'][0]").value("phone.brand.apple"));
        var title = jdbc.queryForObject("SELECT title FROM trade.listings WHERE id=?", String.class, id);
        http.perform(get("/api/trade/listings").param("category", "phone").param("keyword", title)).andExpect(jsonPath("$.items[0].listingId").value(id));
        http.perform(get("/api/trade/listings").param("keyword", title)).andExpect(jsonPath("$.items[0].listingId").value(id));
        http.perform(get("/api/trade/listings").param("category", "").param("keyword", title)).andExpect(jsonPath("$.items[0].listingId").value(id));
        http.perform(get("/api/trade/listings").param("category", "laptop").param("keyword", title)).andExpect(jsonPath("$.items").isEmpty());
        http.perform(get("/api/trade/listings").param("category", "pad").param("keyword", title)).andExpect(jsonPath("$.items").isEmpty());
        var padId = publish("pad");
        var padTitle = jdbc.queryForObject("SELECT title FROM trade.listings WHERE id=?", String.class, padId);
        http.perform(get("/api/trade/listings/" + padId)).andExpect(status().isOk()).andExpect(jsonPath("$.category").value("pad"))
            .andExpect(jsonPath("$.optionLabels['pad.brand'].options[0].label").value("Apple"));
        http.perform(get("/api/trade/listings").param("category", "pad").param("keyword", padTitle)).andExpect(jsonPath("$.items[0].listingId").value(padId));
        orderId(place(buyerA, id, "search-lock"), 201);
        http.perform(get("/api/trade/listings").param("keyword", title)).andExpect(jsonPath("$.items").isEmpty());
        http.perform(get("/api/trade/listings/" + id)).andExpect(jsonPath("$.status").value("LOCKED"));
    }
    @Test void publishingEnforcesVersionCompatibilityExclusionsAndIntegerMoney() throws Exception {
        var body = payload("phone"); body.put("catalogVersion", "old");
        publishInvalid(body, 422); body = payload("phone"); body.put("priceFen", 123.45); publishInvalid(body, 400);
        body = payload("phone"); body.put("sellerId", buyerA); publishInvalid(body, 400);
        body = payload("phone"); body.put("priceFen", 0); publishInvalid(body, 400);
        body = payload("phone"); body.put("selections", Map.of("phone.brand", List.of("phone.brand.google"), "phone.accessories", List.of("phone.accessories.none", "phone.accessories.cable"))); publishInvalid(body, 422);
    }
    private void publishInvalid(Map<String, Object> body, int expected) throws Exception {
        assertEquals(expected, http.perform(post("/api/trade/listings").header("Authorization", token(seller)).contentType("application/json").content(json.writeValueAsBytes(body))).andReturn().getResponse().getStatus());
    }
    @Test void protectedWritesRequireJwtAndIdempotencyKey() throws Exception {
        http.perform(post("/api/trade/orders").contentType("application/json").content("{\"listingId\":\"x\"}")).andExpect(status().isUnauthorized());
        http.perform(post("/api/trade/orders").header("Authorization", token(buyerA)).contentType("application/json").content("{\"listingId\":\"x\"}")).andExpect(status().isBadRequest());
        http.perform(get("/api/trade/orders").header("Authorization", "Bearer malformed")).andExpect(status().isUnauthorized());
        assertEquals(400, place(buyerA, "missing", "bad key").getResponse().getStatus());
    }
}
