package cn.edu.idle.ai;

import cn.edu.idle.common.*;
import cn.edu.idle.common.AiContracts.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.*;
import java.net.*;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.*;
import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(OutputCaptureExtension.class)
class AiHardeningTest {
    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();

    private Facts sampleFacts() {
        var facts = List.of(
            new Fact("phone.brand", "品牌", "configuration", List.of(new Choice("phone.brand.apple", "Apple"))),
            new Fact("phone.model", "型号", "configuration", List.of(new Choice("phone.model.iphone17", "iPhone 17"))),
            new Fact("phone.ram", "运行内存", "configuration", List.of(new Choice("phone.ram.8", "8 GB"))),
            new Fact("phone.storage", "存储容量", "configuration", List.of(new Choice("phone.storage.256", "256 GB"))),
            new Fact("phone.repair", "维修情况", "condition", List.of(new Choice("phone.repair.unknown", "未知"))),
            new Fact("phone.defects", "瑕疵", "condition", List.of(new Choice("phone.defects.frame_dent", "边框磕碰"))),
            new Fact("phone.accessories", "配件", "condition", List.of(new Choice("phone.accessories.none", "无配件")))
        );
        var selections = new LinkedHashMap<String, List<String>>();
        selections.put("phone.brand", List.of("phone.brand.apple"));
        selections.put("phone.model", List.of("phone.model.iphone17"));
        selections.put("phone.ram", List.of("phone.ram.8"));
        selections.put("phone.storage", List.of("phone.storage.256"));
        selections.put("phone.repair", List.of("phone.repair.unknown"));
        selections.put("phone.defects", List.of("phone.defects.frame_dent"));
        selections.put("phone.accessories", List.of("phone.accessories.none"));
        var match = new Match("2026.12.08-v2", "phone", "phone.iphone17.8.256", "phone.condition.like_new", "STRUCTURAL");
        var template = new DraftText("iPhone 17 · 8 GB / 256 GB 二手转让", "品牌：Apple。\n维修情况：未知。\n瑕疵：边框磕碰。\n配件：无配件。");
        return new Facts("phone", "2026.12.08-v2", "phone.iphone17.8.256", "iPhone 17 · 8 GB / 256 GB", selections, facts, match, template);
    }

    @Test void draftValidatorAcceptsNaturalProseAndRejectsContradictionsFabricationsAndMalformedJson() throws Exception {
        var validator = new DraftValidator(JSON);
        var facts = sampleFacts();

        // Natural sincere prose preserving core model, defect, unknown repair, and no fabricated accessories
        String naturalValid = JSON.writeValueAsString(new DraftText(
            "自用 iPhone 17 8GB/256GB 闲置转让",
            "个人自用 iPhone 17，外观有边框磕碰已提前说明，单机出售不含配件，维修情况未知，支持线下当面验机交付。"));
        assertNotNull(validator.validate(naturalValid, facts));

        // Missing core model name in title
        String missingModel = JSON.writeValueAsString(new DraftText(
            "自用苹果手机低价转让",
            "个人自用 iPhone 17，有边框磕碰，维修情况未知，单机无配件，欢迎沟通。"));
        assertEquals("DRAFT_INVALID_OR_UNSAFE",
            assertThrows(ModelFailure.class, () -> validator.validate(missingModel, facts)).getMessage());

        // Contradicts unknown repair with "未拆修"
        String contradictsUnknown = JSON.writeValueAsString(new DraftText(
            "iPhone 17 闲置转让",
            "自用 iPhone 17，原装未拆修，有边框磕碰，维修情况未知，单机无配件，欢迎面交。"));
        assertEquals("DRAFT_INVALID_OR_UNSAFE",
            assertThrows(ModelFailure.class, () -> validator.validate(contradictsUnknown, facts)).getMessage());

        // Fabricates unselected accessory when "无配件" is chosen
        String fabricatedAccessory = JSON.writeValueAsString(new DraftText(
            "iPhone 17 闲置转让",
            "自用 iPhone 17，有边框磕碰，维修情况未知，顺便送充电头和带原包装，支持面交。"));
        assertEquals("DRAFT_INVALID_OR_UNSAFE",
            assertThrows(ModelFailure.class, () -> validator.validate(fabricatedAccessory, facts)).getMessage());

        // Unbacked promise ("包邮" / "七天无理由")
        String unbackedPromise = JSON.writeValueAsString(new DraftText(
            "iPhone 17 闲置转让",
            "自用 iPhone 17，有边框磕碰，维修情况未知，顺丰包邮并支持七天无理由退货。"));
        assertEquals("DRAFT_INVALID_OR_UNSAFE",
            assertThrows(ModelFailure.class, () -> validator.validate(unbackedPromise, facts)).getMessage());

        // Duplicate JSON keys and trailing JSON tokens remain rejected
        String duplicateKeys = "{\"title\":\"hidden\",\"title\":\"iPhone 17 转让\",\"description\":\"自用 iPhone 17，有边框磕碰，维修情况未知，单机出售。\"}" ;
        assertEquals("DRAFT_INVALID_OR_UNSAFE",
            assertThrows(ModelFailure.class, () -> validator.validate(duplicateKeys, facts)).getMessage());
        assertEquals("DRAFT_INVALID_OR_UNSAFE",
            assertThrows(ModelFailure.class, () -> validator.validate(naturalValid + " {}", facts)).getMessage());
    }

    @Test void quoteExplanationValidatorEnforcesGroundedNumbersAndAntiPromiseGuardrails() throws Exception {
        var validator = new QuoteExplanationValidator(JSON);
        var facts = sampleFacts();
        var match = facts.match();
        var quote = new Quote(5, 420000L, 410000L, 430000L, "2026-12-06", "2026.12.06-v1", "SIMULATED", match);
        var baseline = new Match(match.catalogVersion(), match.category(), match.skuId(), "phone.condition.like_new", "NONE");
        var factors = new PriceFactors(baseline, 460000L, List.of(), List.of(
            new PriceFactorPoint("defectGroup", "NONE", "无明显瑕疵", 460000L, 5, 0L),
            new PriceFactorPoint("defectGroup", "STRUCTURAL", "结构磕碰", 420000L, 5, -40000L)
        ));
        var comp = new MarketComp("phone", match.skuId(), 2, 415000L, 425000L, 435000L);

        // Grounded natural explanation with median, range, discount, percentage, and active comp passes
        String valid = JSON.writeValueAsString(Map.of("explanation",
            "近 90 天同款同成色成交参考中位价 ¥4,200（常见区间 ¥4,100～¥4,300），较近新无瑕基准 ¥4,600 低 ¥400（约 8.7%）；当前同款在售 2 件，最低 ¥4,150。"));
        assertNotNull(validator.validateQuoteExplanation(valid, facts, quote, factors, comp, "req-1"));

        // Fabricated price amount is rejected
        String invented = JSON.writeValueAsString(Map.of("explanation",
            "近 90 天同款成交参考中位价 ¥4,200，建议参考市场挂牌 ¥4,550 出售。"));
        assertEquals("EXPLANATION_INVALID",
            assertThrows(ModelFailure.class, () -> validator.validateQuoteExplanation(invented, facts, quote, factors, comp, "req-2")).getMessage());

        // Promise wording ("稳赚" / "包出") is rejected
        String promised = JSON.writeValueAsString(Map.of("explanation",
            "近 90 天同款成交参考中位价 ¥4,200，按这个价格挂牌稳赚包出。"));
        assertEquals("EXPLANATION_INVALID",
            assertThrows(ModelFailure.class, () -> validator.validateQuoteExplanation(promised, facts, quote, factors, comp, "req-3")).getMessage());

        // Insufficient samples (< 5) forbids any price digits
        var lowQuote = new Quote(2, null, null, null, "2026-12-06", "2026.12.06-v1", "SIMULATED", match);
        String lowValid = JSON.writeValueAsString(Map.of("explanation",
            "同配置近期成交记录仅 2 条（不足 5 条），建议结合成色自主定价。"));
        assertNotNull(validator.validateQuoteExplanation(lowValid, facts, lowQuote, null, null, "req-4"));

        String lowWithPrice = JSON.writeValueAsString(Map.of("explanation",
            "同配置近期成交记录仅 2 条（不足 5 条），建议按 ¥4,200 试挂出售。"));
        assertEquals("EXPLANATION_INVALID",
            assertThrows(ModelFailure.class, () -> validator.validateQuoteExplanation(lowWithPrice, facts, lowQuote, null, null, "req-5")).getMessage());
    }

    @Test void styledTemplatesAreDistinctAndPassComplianceAuditWithoutWarnings() {
        var facts = sampleFacts();
        var objective = DraftRules.styledTemplate(facts, DraftRules.STYLE_OBJECTIVE);
        var sincere = DraftRules.styledTemplate(facts, DraftRules.STYLE_SINCERE);
        var concise = DraftRules.styledTemplate(facts, DraftRules.STYLE_CONCISE);

        assertEquals(3, Set.of(objective.title(), sincere.title(), concise.title()).size());
        assertEquals(3, Set.of(objective.description(), sincere.description(), concise.description()).size());

        assertTrue(objective.description().contains("【设备配置】"));
        assertTrue(objective.description().contains("【瑕疵与配件】"));
        assertFalse(sincere.description().contains("【设备配置】"));
        assertFalse(sincere.description().contains("品牌：Apple"));
        assertEquals(3, concise.description().split("\n").length);
        assertTrue(concise.description().contains("｜"));

        for (var draft : List.of(objective, sincere, concise)) {
            var audit = DraftRules.audit(facts, null, draft.title(), draft.description(), null, false);
            assertTrue(audit.passed(), "Template failed audit: " + draft + " -> " + audit.items());
            assertTrue(audit.items().stream().noneMatch(i -> "WARN".equals(i.level())));
            assertTrue(draft.description().contains("边框磕碰"));
            assertTrue(draft.description().contains("维修情况：未知"));
        }
    }

    @Test void deepSeekClientHandlesNullRequestIdAndLogsSanitizedErrors(CapturedOutput output) throws Exception {
        String fakeKey = "super-secret-deepseek-unit-key-never-log";
        String secretBody = "SENSITIVE_PROVIDER_BODY_DO_NOT_LOG";
        var executor = Executors.newCachedThreadPool(Thread.ofPlatform().daemon().factory());
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(executor);
        server.createContext("/http500", exchange -> {
            try {
                exchange.getRequestBody().readAllBytes();
                var bytes = secretBody.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(500, bytes.length);
                try (var out = exchange.getResponseBody()) { out.write(bytes); }
            } catch (Exception ignored) { exchange.close(); }
        });
        server.createContext("/badjson", exchange -> {
            try {
                exchange.getRequestBody().readAllBytes();
                var bytes = "{invalid-json-secret-body".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, bytes.length);
                try (var out = exchange.getResponseBody()) { out.write(bytes); }
            } catch (Exception ignored) { exchange.close(); }
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            var httpErrorClient = new DeepSeekClient(JSON, fakeKey, "mock-deepseek",
                URI.create("http://127.0.0.1:" + port + "/http500"), HttpClient.newHttpClient(), Duration.ofSeconds(2));
            var err1 = assertThrows(ModelFailure.class, () -> httpErrorClient.complete(JSON.createObjectNode(), null));
            assertEquals("MODEL_HTTP_ERROR", err1.getMessage());

            var parseErrorClient = new DeepSeekClient(JSON, fakeKey, "mock-deepseek",
                URI.create("http://127.0.0.1:" + port + "/badjson"), HttpClient.newHttpClient(), Duration.ofSeconds(2));
            var err2 = assertThrows(ModelFailure.class, () -> parseErrorClient.complete(JSON.createObjectNode(), null));
            assertEquals("MODEL_UNAVAILABLE", err2.getMessage());

            String logs = output.getAll();
            assertTrue(logs.contains("event=model_http_error") && logs.contains("status=500"));
            assertTrue(logs.contains("event=model_unavailable") && logs.contains("errorType="));
            assertFalse(logs.contains(fakeKey), "API key must never appear in logs");
            assertFalse(logs.contains("Bearer "), "Authorization header must never appear in logs");
            assertFalse(logs.contains(secretBody), "Upstream response body must never appear in logs");
            assertFalse(logs.contains("invalid-json-secret-body"), "Malformed upstream body must never appear in logs");
        } finally {
            server.stop(0);
            executor.shutdownNow();
        }
    }

    @Test void tradeClientAllowsOmittedOptionalEmptyFieldButRejectsInjectedOrMissingFields() throws Exception {
        var executor = Executors.newCachedThreadPool(Thread.ofPlatform().daemon().factory());
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(executor);
        var responseHolder = new java.util.concurrent.atomic.AtomicReference<Facts>();
        server.createContext("/internal/facts", exchange -> {
            try {
                exchange.getRequestBody().readAllBytes();
                var bytes = JSON.writeValueAsBytes(responseHolder.get());
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (var out = exchange.getResponseBody()) { out.write(bytes); }
            } catch (Exception ignored) { exchange.close(); }
        });
        server.start();
        try {
            var client = new TradeClient(JSON, "http://127.0.0.1:" + server.getAddress().getPort(),
                "fixed-internal-test-token-32-bytes-minimum");
            var base = sampleFacts();
            var requestSelection = new Selection(base.category(), base.catalogVersion(), base.skuId(), base.selections());

            // 1) Result includes an extra omitted optional key with empty list -> allowed
            var withOptionalEmpty = new LinkedHashMap<>(base.selections());
            withOptionalEmpty.put("phone.optional_note", List.of());
            responseHolder.set(new Facts(base.category(), base.catalogVersion(), base.skuId(), base.skuLabel(),
                withOptionalEmpty, base.facts(), base.match(), base.template()));
            var resolved = client.facts(requestSelection, UUID.randomUUID().toString());
            assertEquals(List.of(), resolved.selections().get("phone.optional_note"));

            // 2) Result includes an omitted key with NON-empty values -> rejected (503 TRADE_UNAVAILABLE)
            var withInjectedOption = new LinkedHashMap<>(base.selections());
            withInjectedOption.put("phone.optional_note", List.of("phone.optional_note.injected"));
            responseHolder.set(new Facts(base.category(), base.catalogVersion(), base.skuId(), base.skuLabel(),
                withInjectedOption, base.facts(), base.match(), base.template()));
            var ex1 = assertThrows(ApiException.class, () -> client.facts(requestSelection, UUID.randomUUID().toString()));
            assertEquals(503, ex1.status());

            // 3) Result drops a key that caller provided -> rejected (503 TRADE_UNAVAILABLE)
            var droppedKey = new LinkedHashMap<>(base.selections());
            droppedKey.remove("phone.defects");
            responseHolder.set(new Facts(base.category(), base.catalogVersion(), base.skuId(), base.skuLabel(),
                droppedKey, base.facts(), base.match(), base.template()));
            var ex2 = assertThrows(ApiException.class, () -> client.facts(requestSelection, UUID.randomUUID().toString()));
            assertEquals(503, ex2.status());
        } finally {
            server.stop(0);
            executor.shutdownNow();
        }
    }
}
