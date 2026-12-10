package cn.edu.idle.ai;

import cn.edu.idle.common.AiContracts.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.*;
import java.net.*;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.*;
import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(OutputCaptureExtension.class)
class AdvisorServiceTest {
    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();

    @Test
    void unconfiguredApiKeyMakesZeroExternalCallsAndRunsDeterministicRuleGuide(CapturedOutput output) throws Exception {
        var modelHits = new AtomicInteger();
        var searchCount = new AtomicInteger();
        var executor = Executors.newCachedThreadPool(Thread.ofPlatform().daemon().factory());
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(executor);
        server.createContext("/chat/completions", exchange -> {
            modelHits.incrementAndGet();
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
        });
        server.createContext("/internal/catalog/summary", exchange -> {
            try {
                var brief = new CatalogBrief("2026.12.08-v2", List.of(
                    new CategoryBrief("phone", "手机", List.of("Apple", "华为"), 26),
                    new CategoryBrief("laptop", "笔记本", List.of("Apple", "联想"), 22),
                    new CategoryBrief("pad", "平板", List.of("Apple", "华为"), 12)
                ));
                send(exchange, brief);
            } catch (Exception ignored) { exchange.close(); }
        });
        server.createContext("/internal/market/search", exchange -> {
            try {
                var body = JSON.readTree(exchange.getRequestBody());
                searchCount.incrementAndGet();
                Long maxPrice = body.path("maxPriceFen").isIntegralNumber() ? body.path("maxPriceFen").asLong() : null;
                var candidates = List.of(
                    new MarketCandidate("pad-1", "pad", "pad.ipad_pro_11_m5.12.256.wifi",
                        "iPad Pro 11 (M5) · 12 GB / 256 GB / Wi-Fi 版", "iPad Pro 11 M5 附带手写笔", 610000L,
                        "pad.condition.like_new", "近新", "NONE", List.of(), List.of("手写笔", "充电器"),
                        List.of("电池健康：未知 / 未检测"), "2026-12-08T10:00:00Z")
                );
                // Return empty on overly tight budget to test honest relaxation
                var matched = (maxPrice != null && maxPrice < 600000L) ? List.<MarketCandidate>of() : candidates;
                send(exchange, matched);
            } catch (Exception ignored) { exchange.close(); }
        });
        server.createContext("/internal/quotes", exchange -> {
            try {
                var match = JSON.readValue(exchange.getRequestBody(), Match.class);
                send(exchange, new Quote(5, 640000L, 630000L, 650000L, "2026-12-08", "2026.12.08-v2", "SIMULATED", match));
            } catch (Exception ignored) { exchange.close(); }
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            var tradeClient = new TradeClient(JSON, "http://127.0.0.1:" + port, "fixed-internal-test-token-32-bytes-minimum");
            var offlineModel = new DeepSeekClient(JSON, "REPLACE_WITH_DEEPSEEK_API_KEY", "deepseek-flash",
                URI.create("http://127.0.0.1:" + port + "/chat/completions"), HttpClient.newHttpClient(), Duration.ofSeconds(2));
            var service = new AdvisorService(tradeClient, offlineModel, JSON, 24000L);

            var response = service.advise(new AdvisorRequest("预算 5000 内对比当前在售平板并列出验机重点", List.of(), null, null), "req-offline-1");
            assertEquals(0, modelHits.get(), "Unconfigured key must never perform outbound HTTP request");
            assertEquals("RULE_BASED", response.generationSource());
            assertEquals("智能比价", response.label());
            assertEquals("MODEL_NOT_CONFIGURED", response.reason());
            assertTrue(searchCount.get() >= 2, "Should relax budget filter when strict budget matched nothing");
            assertTrue(response.reply().contains("放宽条件"));
            assertEquals(1, response.recommendations().size());

            var rec = response.recommendations().getFirst();
            assertEquals("pad-1", rec.listingId());
            assertEquals("超值捡漏", rec.valueVerdict());
            assertTrue(rec.valueBadge().contains("低于行情 ¥300"));
            assertTrue(rec.riskAlerts().stream().anyMatch(a -> a.contains("电池健康：未知")));
            assertTrue(rec.inspectionChecklist().stream().anyMatch(s -> s.contains("触控") || s.contains("弯折")));
            assertTrue(rec.inspectionChecklist().stream().anyMatch(s -> s.contains("手写笔")));
            assertTrue(response.trace().size() >= 3);
            assertFalse(output.getAll().contains("REPLACE_WITH_DEEPSEEK_API_KEY"));
        } finally {
            server.stop(0);
            executor.shutdownNow();
        }
    }

    @Test
    void parsesChineseBudgetCategoriesAndValueVerdictsDeterministically() {
        var phoneIntent = AdvisorService.parseIntent(new AdvisorService.ValidatedRequest(
            "预算 5000 内，帮我挑一台性价比最高的在售手机", List.of(), null, null));
        assertEquals("phone", phoneIntent.category());
        assertEquals(500000L, phoneIntent.maxBudgetFen());

        var laptopIntent = AdvisorService.parseIntent(new AdvisorService.ValidatedRequest(
            "6500元左右无明显瑕疵、适合办公开发的在售笔记本", List.of(), null, null));
        assertEquals("laptop", laptopIntent.category());
        assertEquals(650000L, laptopIntent.maxBudgetFen());
        assertTrue(laptopIntent.preferNoDefect());
        assertTrue(laptopIntent.preferOfficeDev());

        var padIntent = AdvisorService.parseIntent(new AdvisorService.ValidatedRequest(
            "6k以内带手写笔的华为平板", List.of(), null, null));
        assertEquals("pad", padIntent.category());
        assertEquals("华为", padIntent.keyword());
        assertEquals(600000L, padIntent.maxBudgetFen());
        assertTrue(padIntent.preferStylus());
        assertFalse(padIntent.preferKeyboard());

        var modelNumberIntent = AdvisorService.parseIntent(new AdvisorService.ValidatedRequest(
            "拯救者 Y7000P 2026 怎么样", List.of(), null, null));
        assertEquals("laptop", modelNumberIntent.category());
        assertEquals("拯救者", modelNumberIntent.keyword());
        assertNull(modelNumberIntent.maxBudgetFen(), "Model year 2026 must not be mistaken as budget");

        // Value evaluation thresholds (integer Fen)
        var match = new Match("2026.12.08-v2", "phone", "phone.iphone17.8.256", "phone.condition.like_new", "NONE");
        var quote = new Quote(5, 460000L, 450000L, 470000L, "2026-12-08", "2026.12.08-v2", "SIMULATED", match);
        assertEquals("超值捡漏", AdvisorService.evaluateValue(430000L, quote).verdict());
        assertEquals("价格合理", AdvisorService.evaluateValue(460000L, quote).verdict());
        assertEquals("略高于行情", AdvisorService.evaluateValue(490000L, quote).verdict());
        var smallQuote = new Quote(2, null, null, null, "2026-12-08", "2026.12.08-v2", "SIMULATED", match);
        assertEquals("暂无行情基准", AdvisorService.evaluateValue(430000L, smallQuote).verdict());
    }

    private static void send(HttpExchange exchange, Object payload) throws Exception {
        var bytes = JSON.writeValueAsBytes(payload);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        try (var out = exchange.getResponseBody()) { out.write(bytes); }
    }
}
