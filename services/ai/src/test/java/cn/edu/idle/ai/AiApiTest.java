package cn.edu.idle.ai;

import cn.edu.idle.common.*;
import cn.edu.idle.common.AiContracts.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.sun.net.httpserver.*;
import java.net.*;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.*;
import org.springframework.boot.test.system.*;
import org.springframework.context.annotation.*;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Fixed HTTP model double. No external URL or real API key is used by this suite. */
@SpringBootTest @AutoConfigureMockMvc @Import(AiApiTest.MockModelConfig.class)
@ExtendWith(OutputCaptureExtension.class)
class AiApiTest {
    static final ObjectMapper JSON=new ObjectMapper().findAndRegisterModules();
    static final Queue<Reply> REPLIES=new ConcurrentLinkedQueue<>();
    static final List<JsonNode> MODEL_REQUESTS=new CopyOnWriteArrayList<>(), QUOTE_REQUESTS=new CopyOnWriteArrayList<>(),
        FACTORS_REQUESTS=new CopyOnWriteArrayList<>(), COMP_REQUESTS=new CopyOnWriteArrayList<>();
    static final List<String> IDS=new CopyOnWriteArrayList<>();
    static final ExecutorService EXECUTOR=Executors.newCachedThreadPool(Thread.ofPlatform().daemon().factory());
    static final HttpServer UPSTREAM=start();
    static final String FAKE_KEY="fixed-fake-test-key-not-a-real-credential";
    static volatile Facts current;
    record Reply(String body,int status,int delayMs) {}
    @Autowired MockMvc http; @Autowired SecretKey key;
    private String token;
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
        registry.add("trade.base-url", () -> "http://127.0.0.1:"+UPSTREAM.getAddress().getPort());
    }
    @TestConfiguration(proxyBeanMethods=false)
    static class MockModelConfig {
        @Bean @Primary ChatModel fixedMock(ObjectMapper mapper) {
            return new DeepSeekClient(mapper,FAKE_KEY,"mock-deepseek",URI.create("http://127.0.0.1:"+UPSTREAM.getAddress().getPort()+"/chat/completions"),
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build(),Duration.ofMillis(700));
        }
    }
    static HttpServer start() {
        try {
            var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0); server.setExecutor(EXECUTOR);
            server.createContext("/chat/completions", exchange -> {
                try {
                    MODEL_REQUESTS.add(JSON.readTree(exchange.getRequestBody())); IDS.add(exchange.getRequestHeaders().getFirst("X-Request-Id"));
                    assertEquals("Bearer "+FAKE_KEY,exchange.getRequestHeaders().getFirst("Authorization"));
                    var reply=REPLIES.poll(); if (reply==null) reply=new Reply("{}",500,0);
                    if (reply.delayMs()>0) Thread.sleep(reply.delayMs());
                    respond(exchange,reply.status(),reply.body());
                } catch (Exception ignored) { exchange.close(); }
            });
            server.createContext("/internal/facts", exchange -> {
                try {
                    var request=JSON.readTree(exchange.getRequestBody()); IDS.add(exchange.getRequestHeaders().getFirst("X-Request-Id"));
                    assertEquals("fixed-internal-test-token-32-bytes-minimum",exchange.getRequestHeaders().getFirst("X-Internal-Token"));
                    if (request.path("selections").isMissingNode() || request.path("selections").size()==0) {
                        respond(exchange,422,"{\"valid\":false,\"errors\":[{\"field\":\"phone.condition\",\"code\":\"REQUIRED\",\"message\":\"请补选成色\",\"allowedValues\":[{\"id\":\"phone.condition.like_new\",\"label\":\"近新\"}]}]}");
                    } else respond(exchange,200,JSON.writeValueAsString(current));
                } catch (Exception ignored) { exchange.close(); }
            });
            server.createContext("/internal/quotes/factors", exchange -> {
                try {
                    var request=JSON.readTree(exchange.getRequestBody()); FACTORS_REQUESTS.add(request); IDS.add(exchange.getRequestHeaders().getFirst("X-Request-Id"));
                    var m=JSON.treeToValue(request,Match.class);
                    boolean small=current.skuId().equals("laptop.air_m5.24.1024") || current.skuId().equals("pad.ipad_pro_11_m5.16.1024.cellular");
                    long baseMedian=switch(current.category()) { case "phone" -> 460000L; case "pad" -> 640000L; default -> 700000L; };
                    long currMedian=switch(current.category()) { case "phone" -> 420000L; case "pad" -> 640000L; default -> 700000L; };
                    var baseline=new Match(m.catalogVersion(),m.category(),m.skuId(),m.category()+".condition.like_new","NONE");
                    var condLadder=List.of(
                        new PriceFactorPoint("condition",m.category()+".condition.like_new","近新",small?null:currMedian,small?2:5,small?null:0L),
                        new PriceFactorPoint("condition",m.category()+".condition.light","轻度使用",currMedian-30000L,5,small?null:-30000L),
                        new PriceFactorPoint("condition",m.category()+".condition.visible","明显痕迹",currMedian-60000L,5,small?null:-60000L)
                    );
                    var defectLadder=List.of(
                        new PriceFactorPoint("defectGroup","NONE","无明显瑕疵",small?null:baseMedian,small?2:5,small?null:0L),
                        new PriceFactorPoint("defectGroup","COSMETIC","外观瑕疵",baseMedian-20000L,5,small?null:-20000L),
                        new PriceFactorPoint("defectGroup","STRUCTURAL","结构磕碰",baseMedian-40000L,5,small?null:-40000L),
                        new PriceFactorPoint("defectGroup","FUNCTIONAL","功能异常",baseMedian-80000L,5,small?null:-80000L)
                    );
                    respond(exchange,200,JSON.writeValueAsString(new PriceFactors(baseline,small?null:baseMedian,condLadder,defectLadder)));
                } catch (Exception ignored) { exchange.close(); }
            });
            server.createContext("/internal/quotes", exchange -> {
                try {
                    var request=JSON.readTree(exchange.getRequestBody()); QUOTE_REQUESTS.add(request); IDS.add(exchange.getRequestHeaders().getFirst("X-Request-Id"));
                    boolean small=current.skuId().equals("laptop.air_m5.24.1024") || current.skuId().equals("pad.ipad_pro_11_m5.16.1024.cellular");
                    long median=switch(current.category()) { case "phone" -> 420000L; case "pad" -> 640000L; default -> 700000L; };
                    long q25=switch(current.category()) { case "phone" -> 410000L; case "pad" -> 630000L; default -> 680000L; };
                    long q75=switch(current.category()) { case "phone" -> 430000L; case "pad" -> 650000L; default -> 720000L; };
                    var quote=new Quote(small?2:5,small?null:median,small?null:q25,small?null:q75,
                        "2026-12-06","2026.12.06-v1","SIMULATED",JSON.treeToValue(request,Match.class));
                    respond(exchange,200,JSON.writeValueAsString(quote));
                } catch (Exception ignored) { exchange.close(); }
            });
            server.createContext("/internal/market/comp", exchange -> {
                try {
                    var request=JSON.readTree(exchange.getRequestBody()); COMP_REQUESTS.add(request); IDS.add(exchange.getRequestHeaders().getFirst("X-Request-Id"));
                    var m=JSON.treeToValue(request,Match.class);
                    MarketComp comp="phone".equals(m.category())
                        ? new MarketComp(m.category(),m.skuId(),2,415000L,425000L,435000L)
                        : new MarketComp(m.category(),m.skuId(),0,null,null,null);
                    respond(exchange,200,JSON.writeValueAsString(comp));
                } catch (Exception ignored) { exchange.close(); }
            });
            server.start(); return server;
        } catch (Exception e) { throw new ExceptionInInitializerError(e); }
    }
    static void respond(HttpExchange exchange,int status,String body) throws Exception {
        var bytes=body.getBytes(StandardCharsets.UTF_8); exchange.getResponseHeaders().set("Content-Type","application/json");
        exchange.sendResponseHeaders(status,bytes.length); try (var output=exchange.getResponseBody()) { output.write(bytes); }
    }
    @AfterAll static void close() { UPSTREAM.stop(0); EXECUTOR.shutdownNow(); }
    @BeforeEach void setup() throws Exception {
        REPLIES.clear(); MODEL_REQUESTS.clear(); QUOTE_REQUESTS.clear(); FACTORS_REQUESTS.clear(); COMP_REQUESTS.clear(); IDS.clear();
        current=fixture("phone.iphone17.8.256");
        var now=Instant.now(); var encoder=new NimbusJwtEncoder(new ImmutableSecret<>(key));
        token="Bearer "+encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(),
            JwtClaimsSet.builder().issuer(SecurityConfig.ISSUER).audience(List.of(SecurityConfig.AUDIENCE)).subject(UUID.randomUUID().toString())
                .claim("username","mock_ai_test").issuedAt(now).expiresAt(now.plusSeconds(600)).build())).getTokenValue();
    }
    static Facts fixture(String skuId) throws Exception {
        var catalog=JSON.readTree(AiApiTest.class.getResourceAsStream("/catalog.json"));
        String category=skuId.substring(0, skuId.indexOf('.')); var selections=new LinkedHashMap<String,List<String>>();
        var facts=new ArrayList<Fact>(); String skuLabel="";
        for (var c:catalog.path("categories")) if (category.equals(c.path("id").asText())) {
            JsonNode sku=null; for (var s:c.path("skus")) if (skuId.equals(s.path("id").asText())) sku=s;
            skuLabel=sku.path("label").asText();
            for (var f:c.path("fields")) {
                String id=f.path("id").asText(), kind=f.path("kind").asText();
                String option=kind.equals("configuration")?sku.path("configuration").path(id).asText():f.path("options").get(0).path("id").asText();
                if (id.equals("phone.repair")) option="phone.repair.unknown";
                if (id.equals("phone.defects")) option="phone.defects.frame_dent";
                if (id.equals("phone.accessories")) option="phone.accessories.cable";
                var chosen=new ArrayList<Choice>(); for (var o:f.path("options")) if (option.equals(o.path("id").asText())) chosen.add(new Choice(option,o.path("label").asText()));
                selections.put(id,List.of(option)); facts.add(new Fact(id,f.path("label").asText(),kind,chosen));
            }
        }
        String description=String.join("\n",facts.stream().map(f -> f.label()+"："+String.join("、",f.options().stream().map(Choice::label).toList())+"。").toList());
        return new Facts(category,catalog.path("version").asText(),skuId,skuLabel,selections,facts,
            new Match(catalog.path("version").asText(),category,skuId,category+".condition.like_new",category.equals("phone")?"STRUCTURAL":"NONE"),
            new DraftText(skuLabel+" 二手转让",description));
    }
    Selection selection() { return new Selection(current.category(),current.catalogVersion(),current.skuId(),current.selections()); }
    JsonNode invoke(String path,Object payload,String requestId) throws Exception {
        return JSON.readTree(http.perform(post(path).header("Authorization",token).header("X-Request-Id",requestId).contentType("application/json").content(JSON.writeValueAsBytes(payload)))
            .andExpect(status().isOk()).andExpect(header().string("X-Request-Id",requestId)).andReturn().getResponse().getContentAsByteArray());
    }
    JsonNode invoke(String path,String requestId) throws Exception { return invoke(path,selection(),requestId); }
    JsonNode invoke(String path) throws Exception { return invoke(path,UUID.randomUUID().toString()); }
    static ObjectNode envelope(String content) {
        var root=JSON.createObjectNode(); var choice=root.putArray("choices").addObject().put("finish_reason","stop");
        choice.putObject("message").put("role","assistant").put("content",content); return root;
    }
    static void reply(JsonNode response) { REPLIES.add(new Reply(response.toString(),200,0)); }
    static ObjectNode toolResponse(Match match, String... toolNames) throws Exception {
        var root=envelope(""); ((ObjectNode)root.path("choices").get(0)).put("finish_reason","tool_calls");
        var arr=((ObjectNode)root.path("choices").get(0).path("message")).putArray("tool_calls");
        var names = toolNames.length == 0 ? new String[]{"get_mock_quote"} : toolNames;
        for (int i=0; i<names.length; i++) {
            var call=arr.addObject().put("id","call_original_"+(i+1)+"_"+names[i]).put("type","function");
            call.putObject("function").put("name",names[i]).put("arguments",JSON.writeValueAsString(match));
        }
        return root;
    }
    static String groundedExplanation(String category, boolean insufficient) {
        if (insufficient) {
            return "{\"explanation\":\"当前同配置近期成交记录仅 2 条（不足 5 条），暂不提供参考价格，建议结合成色自主定价。\"}";
        }
        return switch (category) {
            case "phone" -> "{\"explanation\":\"近 90 天同款同成色成交参考中位价 ¥4,200（常见区间 ¥4,100～¥4,300），较近新无瑕基准 ¥4,600 低 ¥400；当前同款在售 2 件（最低 ¥4,150）。\"}";
            case "pad" -> "{\"explanation\":\"近 90 天同款同成色成交参考中位价 ¥6,400（常见区间 ¥6,300～¥6,500），与近新无瑕基准持平；当前暂无同款在售竞品。\"}";
            default -> "{\"explanation\":\"近 90 天同款同成色成交参考中位价 ¥7,000（常见区间 ¥6,800～¥7,200），与近新无瑕基准持平；当前暂无同款在售竞品。\"}";
        };
    }

    @ParameterizedTest @ValueSource(strings={"phone.iphone17.8.256","laptop.air_m5.16.512","pad.ipad_pro_11_m5.12.256.wifi"})
    void validAiDraftRetainsAllFactsAndNeverPublishes(String sku) throws Exception {
        current=fixture(sku); reply(envelope(JSON.writeValueAsString(current.template())));
        var result=invoke("/api/ai/drafts"); assertEquals("AI",result.path("generationSource").asText()); assertEquals("AI 文案",result.path("label").asText());
        assertEquals("objective",result.path("style").asText()); assertTrue(result.path("auditHints").isArray());
        assertEquals(current.template().description(),result.path("description").asText()); assertEquals(1,MODEL_REQUESTS.size()); assertTrue(QUOTE_REQUESTS.isEmpty());
        var request=MODEL_REQUESTS.getFirst(); assertEquals("json_object",request.path("response_format").path("type").asText());
        assertTrue(request.path("messages").get(0).path("content").asText().contains("JSON 示例"));
        assertEquals("mock-deepseek",request.path("model").asText()); assertEquals("disabled",request.path("thinking").path("type").asText());
    }

    @ParameterizedTest @ValueSource(strings={"objective","sincere","concise"})
    void multiStyleNaturalLanguageDraftsPassGuardrailsAndTemplateFallbackPreservesStyle(String style) throws Exception {
        var natural = new DraftText(
            "自用 iPhone 17 8GB/256GB 闲置出",
            "个人自用 iPhone 17，近新成色，有边框磕碰已如实说明，附带数据线，维修情况未知，支持线下当面验机交付。"
        );
        reply(envelope(JSON.writeValueAsString(natural)));
        var req = new DraftRequest(current.category(), current.catalogVersion(), current.skuId(), current.selections(), style);
        var result = invoke("/api/ai/drafts", req, UUID.randomUUID().toString());
        assertEquals("AI", result.path("generationSource").asText());
        assertEquals(style, result.path("style").asText());
        assertEquals(natural.title(), result.path("title").asText());
        assertEquals(natural.description(), result.path("description").asText());
        assertTrue(MODEL_REQUESTS.getFirst().path("messages").get(1).path("content").asText().contains("style=" + style));

        // Model failure falls back to styled template preserving style
        REPLIES.add(new Reply("{}", 500, 0));
        var fallback = invoke("/api/ai/drafts", req, UUID.randomUUID().toString());
        assertEquals("TEMPLATE", fallback.path("generationSource").asText());
        assertEquals("智能草稿", fallback.path("label").asText());
        assertEquals(style, fallback.path("style").asText());
        assertTrue(fallback.path("description").asText().contains("边框磕碰"));
    }

    @Test void invalidStyleReturns400BeforeCallingTradeOrModel() throws Exception {
        var badReq = new DraftRequest(current.category(), current.catalogVersion(), current.skuId(), current.selections(), "marketing");
        http.perform(post("/api/ai/drafts").header("Authorization", token).contentType("application/json").content(JSON.writeValueAsBytes(badReq)))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_STYLE"));
        assertTrue(MODEL_REQUESTS.isEmpty());
        assertTrue(IDS.isEmpty());
    }

    @ParameterizedTest @NullSource @ValueSource(strings={"","   ","{}","null","[]","{broken","{\"title\":\"x\",\"description\":\"y\",\"extra\":true}"})
    void emptyJsonMalformedOrWrongFieldsProduceTemplate(String content) throws Exception {
        reply(envelope(content)); var result=invoke("/api/ai/drafts");
        assertEquals("TEMPLATE",result.path("generationSource").asText()); assertEquals("智能草稿",result.path("label").asText());
        assertTrue(result.path("description").asText().contains("维修情况：未知")); assertTrue(result.path("description").asText().contains("边框磕碰"));
        assertTrue(result.path("description").asText().contains("数据线")); assertEquals(1,MODEL_REQUESTS.size());
    }
    @ParameterizedTest @ValueSource(strings={"promise","unknown","defect","accessory","length","configuration","extraFact","duplicateJson","trailingJson"})
    void fabricatedPromisesChangedUnknownOmittedFactsAndOverlongTextFallBack(String scenario) throws Exception {
        String title=current.template().title(),description=current.template().description();
        switch (scenario) {
            case "promise" -> description+="保证无维修、包邮保修。";
            case "unknown" -> description=description.replace("维修情况：未知。","维修情况：无维修。");
            case "defect" -> description=description.replace("边框磕碰", "未发现明显瑕疵");
            case "accessory" -> description=description.replace("数据线", "充电头");
            case "length" -> title="长".repeat(161);
            case "configuration" -> title="iPhone 17 · 8 GB / 512 GB 二手转让";
            case "extraFact" -> description+="电池健康100%。";
        }
        String content=JSON.writeValueAsString(new DraftText(title,description));
        if (scenario.equals("duplicateJson")) content=content.replaceFirst("\\{","{\"title\":\"hidden\",");
        if (scenario.equals("trailingJson")) content+=" {}";
        reply(envelope(content)); assertEquals("TEMPLATE",invoke("/api/ai/drafts").path("generationSource").asText());
    }
    @Test void modelTimeoutAndHttpFailureProduceTemplate() throws Exception {
        REPLIES.add(new Reply(envelope("{}").toString(),200,1800)); var result=invoke("/api/ai/drafts");
        assertEquals("TEMPLATE",result.path("generationSource").asText()); assertEquals("MODEL_TIMEOUT",result.path("reason").asText());
        REPLIES.add(new Reply("provider error must not be logged",500,0));
        assertEquals("MODEL_HTTP_ERROR",invoke("/api/ai/drafts").path("reason").asText());
    }

    @ParameterizedTest @ValueSource(strings={"phone.iphone17.8.256","laptop.air_m5.16.512","laptop.air_m5.24.1024","pad.ipad_pro_11_m5.12.256.wifi","pad.ipad_pro_11_m5.16.1024.cellular"})
    void validAgentUsesParallelThreeToolsOriginalIdsAndOnlyTradePrices(String sku) throws Exception {
        boolean insufficient=sku.equals("laptop.air_m5.24.1024") || sku.equals("pad.ipad_pro_11_m5.16.1024.cellular");
        current=fixture(sku);
        reply(toolResponse(current.match(), "get_mock_quote", "get_price_factors", "get_active_market_comp"));
        reply(envelope(groundedExplanation(current.category(), insufficient)));
        String id=UUID.randomUUID().toString(); var result=invoke("/api/ai/quotes",id);
        assertEquals("AI_TOOL",result.path("generationSource").asText());
        assertEquals(2,MODEL_REQUESTS.size()); assertEquals(1,QUOTE_REQUESTS.size());
        assertEquals(1,FACTORS_REQUESTS.size()); assertEquals(1,COMP_REQUESTS.size());
        assertEquals(JSON.valueToTree(current.match()),QUOTE_REQUESTS.getFirst());
        assertTrue(IDS.stream().allMatch(id::equals));
        var second=MODEL_REQUESTS.get(1); assertEquals("none",second.path("tool_choice").asText());
        assertEquals("call_original_1_get_mock_quote",second.path("messages").get(3).path("tool_call_id").asText());
        assertEquals("call_original_2_get_price_factors",second.path("messages").get(4).path("tool_call_id").asText());
        assertEquals("call_original_3_get_active_market_comp",second.path("messages").get(5).path("tool_call_id").asText());
        assertEquals(result.path("quote"),JSON.readTree(second.path("messages").get(3).path("content").asText()));
        assertEquals(3, result.path("trace").size());
        for (var request:MODEL_REQUESTS) assertEquals("disabled",request.path("thinking").path("type").asText());
        if (insufficient) {
            assertEquals(2,result.path("quote").path("count").asInt());
            for (var f:List.of("medianFen","q25Fen","q75Fen")) assertTrue(result.path("quote").path(f).isNull());
            assertTrue(result.path("strategy").isNull());
        } else {
            int expectedMedian = sku.startsWith("phone")?420000:sku.startsWith("pad")?640000:700000;
            assertEquals(expectedMedian, result.path("quote").path("medianFen").asInt());
            assertEquals(expectedMedian, result.path("strategy").path("balancedFen").asInt());
            assertFalse(result.path("factors").isNull());
            assertFalse(result.path("marketComp").isNull());
        }
    }

    @Test void serialTwoRoundToolCallsCompleteInThreeRequestsWithFullTrace() throws Exception {
        reply(toolResponse(current.match(), "get_mock_quote"));
        reply(toolResponse(current.match(), "get_price_factors", "get_active_market_comp"));
        reply(envelope(groundedExplanation("phone", false)));
        String id = UUID.randomUUID().toString();
        var result = invoke("/api/ai/quotes", id);
        assertEquals("AI_TOOL", result.path("generationSource").asText());
        assertEquals(3, MODEL_REQUESTS.size());
        assertEquals("none", MODEL_REQUESTS.get(2).path("tool_choice").asText());
        assertEquals(1, QUOTE_REQUESTS.size());
        assertEquals(1, FACTORS_REQUESTS.size());
        assertEquals(1, COMP_REQUESTS.size());
        assertEquals(3, result.path("trace").size());
        assertEquals(420000, result.path("strategy").path("balancedFen").asInt());
        assertEquals(460000, result.path("factors").path("baselineMedianFen").asInt());
        assertEquals(2, result.path("marketComp").path("activeCount").asInt());
    }

    @Test void explanationTrimsOuterWhitespaceWithoutRelaxingPriceOrFieldChecks() throws Exception {
        reply(toolResponse(current.match(), "get_mock_quote", "get_price_factors", "get_active_market_comp"));
        var content=JSON.createObjectNode().put("explanation"," \n近 90 天同款同成色成交参考中位价 ¥4,200（区间 ¥4,100～¥4,300），较近新无瑕基准低 ¥400。\n ").toString();
        reply(envelope(content)); var result=invoke("/api/ai/quotes");
        assertEquals("AI_TOOL",result.path("generationSource").asText()); assertEquals(420000,result.path("quote").path("medianFen").asInt());
        assertEquals(2,MODEL_REQUESTS.size()); assertEquals(1,QUOTE_REQUESTS.size());
    }

    @ParameterizedTest @ValueSource(strings={"inventedAmount","ungroundedDiscount","extraPriceField","promise","missingContext","insufficientWithPrice"})
    void invalidExplanationStillFallsBackDespiteFinalJsonInstruction(String scenario) throws Exception {
        if ("insufficientWithPrice".equals(scenario)) {
            current = fixture("laptop.air_m5.24.1024");
        }
        reply(toolResponse(current.match(), "get_mock_quote", "get_price_factors", "get_active_market_comp"));
        var text=JSON.createObjectNode().put("explanation",switch(scenario) {
            case "inventedAmount" -> "根据近期成交行情，建议直接挂牌 99999 元出售，当前需求不错。";
            case "ungroundedDiscount" -> "近 90 天成交中位价 ¥4,200，较基准低 1000 元左右，建议合理定价。";
            case "promise" -> "近 90 天成交参考中位价 ¥4,200，挂这个价保证能按建议价格成交。";
            case "missingContext" -> "这台机器平时使用顺手，外观干净整洁，适合通勤与日常办公使用。";
            case "insufficientWithPrice" -> "同配置近期成交记录仅 2 条不足 5 条，但建议挂牌 8500 元出售。";
            default -> "近 90 天同款同成色成交参考中位价 ¥4,200（区间 ¥4,100～¥4,300），较近新无瑕基准低 ¥400。";
        });
        if (scenario.equals("extraPriceField")) text.put("medianFen",9999900);
        reply(envelope(text.toString())); var result=invoke("/api/ai/quotes");
        assertEquals("STATISTICS",result.path("generationSource").asText()); assertEquals("EXPLANATION_INVALID",result.path("reason").asText());
        assertEquals(2,MODEL_REQUESTS.size()); assertEquals(1,QUOTE_REQUESTS.size());
        if ("insufficientWithPrice".equals(scenario)) {
            assertTrue(result.path("quote").path("medianFen").isNull());
        } else {
            assertEquals(420000,result.path("quote").path("medianFen").asInt());
            assertEquals(420000,result.path("strategy").path("balancedFen").asInt());
        }
    }

    @ParameterizedTest @ValueSource(strings={"catalogVersion","category","skuId","condition","defectGroup","extra","malformed"})
    void toolArgumentsCannotChangeOriginalOptions(String field) throws Exception {
        var response=toolResponse(current.match(), "get_mock_quote"); var call=(ObjectNode)response.path("choices").get(0).path("message").path("tool_calls").get(0).path("function");
        var args=(ObjectNode)JSON.valueToTree(current.match()); args.put(field,"tampered"); call.put("arguments",field.equals("malformed")?"{broken":args.toString());
        reply(response); var result=invoke("/api/ai/quotes");
        assertEquals("STATISTICS",result.path("generationSource").asText()); assertEquals("TOOL_ARGUMENT_MISMATCH",result.path("reason").asText());
        assertEquals(1,MODEL_REQUESTS.size()); assertEquals(1,QUOTE_REQUESTS.size()); assertEquals(JSON.valueToTree(current.match()),QUOTE_REQUESTS.getFirst());
        assertEquals(420000,result.path("quote").path("medianFen").asInt());
    }

    @Test void firstModelTimeoutFallsBackToOriginalStatistics(CapturedOutput output) throws Exception {
        String id=UUID.randomUUID().toString(); long start=System.nanoTime();
        REPLIES.add(new Reply("{}",200,1800)); var result=invoke("/api/ai/quotes",id);
        long elapsed=(System.nanoTime()-start)/1_000_000;
        assertEquals("MODEL_TIMEOUT",result.path("reason").asText()); assertEquals("STATISTICS",result.path("generationSource").asText());
        assertEquals(1,MODEL_REQUESTS.size()); assertEquals(1,QUOTE_REQUESTS.size());
        assertEquals(id,result.path("requestId").asText()); assertTrue(IDS.size()>=3);
        assertTrue(IDS.stream().allMatch(id::equals)); assertTrue(elapsed<3000);
        assertEquals(420000,result.path("strategy").path("balancedFen").asInt());
        assertEquals(460000,result.path("factors").path("baselineMedianFen").asInt());
        assertEquals(3,result.path("trace").size());
        String trace=output.getAll();
        for (String event:List.of("facts_resolved","model_request","quote_result","ai_result"))
            assertTrue(trace.lines().anyMatch(line -> line.contains("requestId="+id) && line.contains("event="+event)));
        assertTrue(trace.contains("reason=MODEL_TIMEOUT")); assertFalse(trace.contains(FAKE_KEY));
        System.out.println("TIMEOUT_EVIDENCE "+JSON.writeValueAsString(Map.of("requestId",id,"elapsedMs",elapsed,
            "injectedDelayMs",1800,"timeoutMs",700,"reason","MODEL_TIMEOUT","generationSource","STATISTICS",
            "medianFen",result.path("quote").path("medianFen").asInt(),"correlatedHttpHops",IDS.size(),"passed",true)));
    }

    @ParameterizedTest @ValueSource(strings={"timeout","duplicateToolCall","fourthToolCall","inventedPrice","empty"})
    void secondFailureKeepsOriginalStatisticsAndRespectsToolBudget(String failure) throws Exception {
        if ("fourthToolCall".equals(failure)) {
            reply(toolResponse(current.match(), "get_mock_quote"));
            reply(toolResponse(current.match(), "get_price_factors"));
            reply(toolResponse(current.match(), "get_active_market_comp"));
            var result = invoke("/api/ai/quotes");
            assertEquals("STATISTICS", result.path("generationSource").asText());
            assertEquals("TOOL_BUDGET_EXCEEDED", result.path("reason").asText());
            assertEquals(3, MODEL_REQUESTS.size());
            assertEquals(420000, result.path("quote").path("medianFen").asInt());
            return;
        }
        reply(toolResponse(current.match(), "get_mock_quote", "get_price_factors", "get_active_market_comp"));
        switch (failure) {
            case "timeout" -> REPLIES.add(new Reply("{}",200,1800));
            case "duplicateToolCall" -> reply(toolResponse(current.match(), "get_mock_quote"));
            case "inventedPrice" -> reply(envelope("{\"explanation\":\"建议99999元\",\"medianFen\":9999900}"));
            default -> reply(envelope("{}"));
        }
        var result=invoke("/api/ai/quotes"); assertEquals("STATISTICS",result.path("generationSource").asText());
        assertEquals(420000,result.path("quote").path("medianFen").asInt()); assertEquals(2,MODEL_REQUESTS.size()); assertEquals(1,QUOTE_REQUESTS.size());
    }

    @Test void duplicateParallelCallsOrNoToolUseOnlyOriginalStatistics() throws Exception {
        var response=toolResponse(current.match(), "get_mock_quote", "get_mock_quote");
        reply(response); assertEquals("STATISTICS",invoke("/api/ai/quotes").path("generationSource").asText());
        reply(envelope("我猜是4200元")); assertEquals("STATISTICS",invoke("/api/ai/quotes").path("generationSource").asText());
        assertEquals(2,MODEL_REQUESTS.size()); assertEquals(2,QUOTE_REQUESTS.size());
    }

    @Test void insufficientSamplesRemainNullAfterModelFailure() throws Exception {
        current=fixture("laptop.air_m5.24.1024"); reply(envelope("{}")); var result=invoke("/api/ai/quotes");
        assertEquals("STATISTICS",result.path("generationSource").asText()); assertEquals(2,result.path("quote").path("count").asInt());
        for (var field:List.of("medianFen","q25Fen","q75Fen")) assertTrue(result.path("quote").path(field).isNull());
        assertTrue(result.path("strategy").isNull());
    }

    @Test void prePublishAuditDetectsContradictionsAndSupportsAiPolishAndRuleFallback() throws Exception {
        // 1) Contradictory draft: AI tries to say "全部通过" -> rejected -> falls back to RULES with passed=false
        var risky = new AuditRequest(current.category(), current.catalogVersion(), current.skuId(), current.selections(),
            "iPhone 17 全新无瑕", "个人自用绝对无修、无维修，送充电头。", 620000L);
        reply(envelope("{\"summary\":\"全部通过，可直接发布！\"}"));
        var riskyResult = invoke("/api/ai/drafts/audit", risky, UUID.randomUUID().toString());
        assertFalse(riskyResult.path("passed").asBoolean());
        assertEquals("RULES", riskyResult.path("generationSource").asText());
        assertEquals(2, riskyResult.path("trace").size());
        assertTrue(riskyResult.toString().contains("边框磕碰"));
        assertTrue(riskyResult.toString().contains("充电头"));

        // 2) Compliant draft with online model polishing summary -> AI_AUDIT & passed=true
        var clean = new AuditRequest(current.category(), current.catalogVersion(), current.skuId(), current.selections(),
            "iPhone 17 8GB/256GB 闲置转让",
            "自用 iPhone 17，近新成色，边框磕碰已如实说明，附带数据线，维修情况未知，支持同城当面验机交付。",
            420000L);
        reply(envelope("{\"summary\":\"文案已如实说明边框磕碰、数据线及未知维修项，定价合理，可直接确认发布。\"}"));
        var cleanAi = invoke("/api/ai/drafts/audit", clean, UUID.randomUUID().toString());
        assertTrue(cleanAi.path("passed").asBoolean());
        assertEquals("AI_AUDIT", cleanAi.path("generationSource").asText());
        assertTrue(cleanAi.path("summary").asText().contains("边框磕碰"));

        // 3) Model timeout gracefully returns deterministic RULES result
        REPLIES.add(new Reply("{}", 200, 1800));
        var cleanFallback = invoke("/api/ai/drafts/audit", clean, UUID.randomUUID().toString());
        assertTrue(cleanFallback.path("passed").asBoolean());
        assertEquals("RULES", cleanFallback.path("generationSource").asText());
        assertEquals("MODEL_TIMEOUT", cleanFallback.path("reason").asText());

        // 4) Invalid priceFen rejected with 400
        var invalidPrice = new AuditRequest(current.category(), current.catalogVersion(), current.skuId(), current.selections(),
            "iPhone 17", "测试详情测试详情测试详情测试详情测试详情", 0L);
        http.perform(post("/api/ai/drafts/audit").header("Authorization", token).contentType("application/json").content(JSON.writeValueAsBytes(invalidPrice)))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PRICE"));
    }

    @Test void missingOptionsReturnChoicesBeforeAnyModelCallAndJwtIsRequired() throws Exception {
        for (var path:List.of("/api/ai/drafts","/api/ai/drafts/audit","/api/ai/quotes")) {
            http.perform(post(path).header("Authorization",token).contentType("application/json").content("{\"category\":\"phone\"}"))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.errors[0].allowedValues[0].id").value("phone.condition.like_new"));
            http.perform(post(path).contentType("application/json").content("{}")).andExpect(status().isUnauthorized());
            http.perform(post(path).header("Authorization",token).contentType("application/json").content("{\"extra\":true}")).andExpect(status().isBadRequest());
        }
        assertTrue(MODEL_REQUESTS.isEmpty()); assertTrue(QUOTE_REQUESTS.isEmpty());
    }
    @Test void traceUsesOneRequestIdPromptVersionModelAndNeverLogsCredential(CapturedOutput output) throws Exception {
        reply(toolResponse(current.match(), "get_mock_quote", "get_price_factors", "get_active_market_comp"));
        reply(envelope(groundedExplanation("phone", false))); String id=UUID.randomUUID().toString();
        invoke("/api/ai/quotes",id);
        assertTrue(output.getAll().contains("requestId="+id)); assertTrue(output.getAll().contains("promptVersion="+AiService.QUOTE_PROMPT));
        assertTrue(output.getAll().contains("event=quote_result")); assertTrue(output.getAll().contains("model=mock-deepseek"));
        assertFalse(output.getAll().contains(FAKE_KEY)); assertFalse(output.getAll().contains("Bearer "));
    }
    @Test void unconfiguredKeyMakesNoHttpRequest() {
        var client=new DeepSeekClient(JSON,"","mock-deepseek",URI.create("http://127.0.0.1:"+UPSTREAM.getAddress().getPort()+"/chat/completions"),HttpClient.newHttpClient(),Duration.ofMillis(700));
        assertEquals("MODEL_NOT_CONFIGURED",assertThrows(ModelFailure.class,() -> client.complete(JSON.createObjectNode(),UUID.randomUUID().toString())).getMessage());
        assertTrue(MODEL_REQUESTS.isEmpty());
    }
}
