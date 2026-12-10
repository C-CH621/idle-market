package cn.edu.idle.ai;

import cn.edu.idle.common.*;
import cn.edu.idle.common.AiContracts.*;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.*;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.*;
import org.springframework.stereotype.Service;

@Service
public class AdvisorService {
    public static final String ADVISOR_PROMPT = "buyer-advisor-agent-v1";

    static final String TOOL_CATALOG_SUMMARY = "get_catalog_summary";
    static final String TOOL_SEARCH_LISTINGS = "search_active_listings";
    static final String TOOL_MOCK_QUOTE = "get_mock_quote";
    static final String TOOL_PRICE_FACTORS = "get_price_factors";

    private static final Set<String> ALLOWED_TOOLS = Set.of(
        TOOL_CATALOG_SUMMARY, TOOL_SEARCH_LISTINGS, TOOL_MOCK_QUOTE, TOOL_PRICE_FACTORS
    );
    private static final Set<String> ALLOWED_CATEGORIES = Set.of("phone", "laptop", "pad");
    private static final Set<String> ALLOWED_DEFECT_GROUPS = Set.of("NONE", "COSMETIC", "STRUCTURAL", "FUNCTIONAL");
    private static final Set<String> ALLOWED_ROLES = Set.of("user", "assistant");

    private static final int MAX_HISTORY_TURNS = 6;
    private static final int MAX_TURN_LENGTH = 600;
    private static final int MAX_TOOL_ROUNDS = 3;
    private static final int MAX_MODEL_REQUESTS = 4;
    private static final int MAX_TOOL_CALLS = 8;
    private static final int MAX_RECOMMENDATIONS = 3;

    private static final List<String> FORBIDDEN_PROMISES = List.of(
        "保证成交", "稳赚", "必卖", "包出", "假一赔十", "官方质保", "官翻保修",
        "包退包换", "绝对无瑕", "保证无修", "保证无维修", "肯定无修"
    );

    private static final Pattern BUDGET_K_PATTERN = Pattern.compile("([0-9]+(?:\\.[0-9]+)?)\\s*(?:[kK]|千)");
    private static final Pattern BUDGET_WAN_PATTERN = Pattern.compile("([0-9]+(?:\\.[0-9]+)?)\\s*万");
    private static final Pattern BUDGET_PREFIX_PATTERN = Pattern.compile(
        "(?:预算|不超过|最多|至多|低于|小于|封顶|控制在|<=|≤)\\D{0,4}([0-9]{3,6})(?:\\s*(?:元|块|以内|以下|内|左右))?");
    private static final Pattern BUDGET_SUFFIX_PATTERN = Pattern.compile(
        "(?<![0-9A-Za-z])([0-9]{3,6})\\s*(?:元|块|以内|以下|内|左右|预算)");
    private static final Pattern BUDGET_BARE_PATTERN = Pattern.compile(
        "(?<![0-9A-Za-z.])([1-9][0-9]{3,4})(?![0-9A-Za-z.]|\\s*(?:GB|TB|MB|Hz|W|mAh|年))", Pattern.CASE_INSENSITIVE);

    private static final List<BrandCue> BRAND_CUES = List.of(
        new BrandCue("iphone", "iPhone", "phone"),
        new BrandCue("pixel", "Pixel", "phone"),
        new BrandCue("mate 80", "Mate 80", "phone"),
        new BrandCue("mate80", "Mate 80", "phone"),
        new BrandCue("pura", "Pura", "phone"),
        new BrandCue("magic", "Magic", "phone"),
        new BrandCue("小米", "Xiaomi", "phone"),
        new BrandCue("xiaomi", "Xiaomi", "phone"),
        new BrandCue("vivo", "vivo", "phone"),
        new BrandCue("x300", "X300", "phone"),
        new BrandCue("oppo", "OPPO", "phone"),
        new BrandCue("find x", "Find X", "phone"),
        new BrandCue("荣耀", "荣耀", "phone"),
        new BrandCue("macbook", "MacBook", "laptop"),
        new BrandCue("thinkpad", "ThinkPad", "laptop"),
        new BrandCue("拯救者", "拯救者", "laptop"),
        new BrandCue("legion", "拯救者", "laptop"),
        new BrandCue("小新", "小新", "laptop"),
        new BrandCue("xiaoxin", "小新", "laptop"),
        new BrandCue("rog", "ROG", "laptop"),
        new BrandCue("魔霸", "ROG", "laptop"),
        new BrandCue("天选", "天选", "laptop"),
        new BrandCue("暗影精灵", "暗影精灵", "laptop"),
        new BrandCue("omen", "暗影精灵", "laptop"),
        new BrandCue("战66", "战66", "laptop"),
        new BrandCue("xps", "XPS", "laptop"),
        new BrandCue("alienware", "Alienware", "laptop"),
        new BrandCue("外星人", "Alienware", "laptop"),
        new BrandCue("联想", "联想", "laptop"),
        new BrandCue("华硕", "华硕", "laptop"),
        new BrandCue("惠普", "惠普", "laptop"),
        new BrandCue("戴尔", "戴尔", "laptop"),
        new BrandCue("ipad", "iPad", "pad"),
        new BrandCue("matepad", "MatePad", "pad"),
        new BrandCue("华为", "华为", null),
        new BrandCue("huawei", "华为", null),
        new BrandCue("apple", "Apple", null),
        new BrandCue("苹果", "Apple", null),
        new BrandCue("google", "Google", "phone")
    );

    private static final Logger LOG = LoggerFactory.getLogger(AdvisorService.class);

    private final TradeClient trade;
    private final ChatModel model;
    private final ObjectMapper json;
    private final long advisorBudgetMs;

    @Autowired
    public AdvisorService(TradeClient trade, ChatModel model, ObjectMapper json,
                          @Value("${ai.advisor-budget-ms:24000}") long advisorBudgetMs) {
        this.trade = trade;
        this.model = model;
        this.json = json.copy()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        this.advisorBudgetMs = advisorBudgetMs;
    }

    public AdvisorResponse advise(AdvisorRequest request, String requestId) {
        long start = System.nanoTime();
        var validated = validateRequest(request);
        long deadlineNanos = start + TimeUnit.MILLISECONDS.toNanos(advisorBudgetMs);

        var state = new RunState();
        try {
            var body = buildInitialRequest(validated);
            var messages = (ArrayNode) body.get("messages");
            JsonNode finalMessage = null;

            for (int round = 0; round < MAX_MODEL_REQUESTS; round++) {
                boolean mustFinish = (round == MAX_TOOL_ROUNDS) || (state.totalToolCalls >= MAX_TOOL_CALLS);
                if (mustFinish) {
                    body.put("tool_choice", "none");
                    body.set("response_format", json.createObjectNode().put("type", "json_object"));
                    messages.addObject().put("role", "user").put("content",
                        "工具调用已结束，不再调用任何工具。请严格仅输出 JSON 对象（包含 reply、recommendations、followUpQuestions），"
                        + "每个推荐的 listingId 必须逐字来自 search_active_listings 返回的真实在售商品，绝不编造任何不存在的 ID。");
                }

                var responseMsg = message(model.complete(body, requestId, remainingBudget(deadlineNanos)));
                var calls = responseMsg.path("tool_calls");
                boolean hasCalls = calls.isArray() && !calls.isEmpty();

                if (mustFinish) {
                    if (hasCalls) throw new ModelFailure("TOOL_BUDGET_EXCEEDED");
                    finalMessage = responseMsg;
                    break;
                }

                if (!hasCalls) {
                    if (!state.searchCalled) throw new ModelFailure("TOOL_CALL_REQUIRED_OR_BUDGET");
                    finalMessage = responseMsg;
                    break;
                }

                if (state.totalToolCalls + calls.size() > MAX_TOOL_CALLS) {
                    throw new ModelFailure("TOOL_BUDGET_EXCEEDED");
                }

                var parsedCalls = validateToolCalls(calls);
                var assistant = json.createObjectNode().put("role", "assistant");
                assistant.putNull("content");
                assistant.set("tool_calls", calls);
                messages.add(assistant);

                for (var call : parsedCalls) {
                    state.totalToolCalls++;
                    Object result = executeTool(call, state, requestId);
                    messages.addObject()
                        .put("role", "tool")
                        .put("tool_call_id", call.callId())
                        .put("content", json.writeValueAsString(result));
                }
            }

            if (finalMessage == null || !state.searchCalled) {
                throw new ModelFailure("TOOL_CALL_REQUIRED_OR_BUDGET");
            }

            var grounded = validateAndGround(finalMessage.path("content").asText(""), state, requestId);
            trace(requestId, "AI_AGENT", null, start);
            return new AdvisorResponse(
                grounded.reply(), grounded.recommendations(), grounded.followUpQuestions(),
                "AI_AGENT", "AI 选机顾问", null, requestId, model.model(), ADVISOR_PROMPT,
                List.copyOf(state.traceSteps)
            );
        } catch (ModelFailure failure) {
            return ruleBasedFallback(validated, state, requestId, failure.getMessage(), start);
        } catch (JsonProcessingException invalid) {
            return ruleBasedFallback(validated, state, requestId, "ADVISOR_OUTPUT_INVALID", start);
        }
    }

    private ValidatedRequest validateRequest(AdvisorRequest request) {
        if (request == null || request.query() == null) {
            throw new ApiException(400, "INVALID_ADVISOR_REQUEST", "请用 2–400 字描述您的选购需求");
        }
        String query = request.query().strip();
        if (query.length() < 2 || query.length() > 400) {
            throw new ApiException(400, "INVALID_ADVISOR_REQUEST", "选购需求长度须为 2–400 字");
        }
        String preferredCategory = request.preferredCategory() == null ? "" : request.preferredCategory().strip();
        if (!preferredCategory.isEmpty() && !ALLOWED_CATEGORIES.contains(preferredCategory)) {
            throw new ApiException(400, "INVALID_ADVISOR_REQUEST", "偏好品类仅支持 phone / laptop / pad");
        }
        Long maxBudgetFen = request.maxBudgetFen();
        if (maxBudgetFen != null && (maxBudgetFen < 1 || maxBudgetFen > 100_000_000L)) {
            throw new ApiException(400, "INVALID_ADVISOR_REQUEST", "最高预算须为 1–100000000 的整数分");
        }
        var sanitizedHistory = new ArrayList<AdvisorTurn>();
        if (request.history() != null) {
            for (var turn : request.history()) {
                if (turn == null || turn.role() == null || !ALLOWED_ROLES.contains(turn.role().strip())
                    || turn.content() == null || turn.content().isBlank() || turn.content().strip().length() > MAX_TURN_LENGTH) {
                    throw new ApiException(400, "INVALID_ADVISOR_REQUEST", "对话历史仅允许 user/assistant 角色且单条不超过 600 字");
                }
                sanitizedHistory.add(new AdvisorTurn(turn.role().strip(), turn.content().strip()));
            }
            if (sanitizedHistory.size() > MAX_HISTORY_TURNS) {
                sanitizedHistory = new ArrayList<>(sanitizedHistory.subList(sanitizedHistory.size() - MAX_HISTORY_TURNS, sanitizedHistory.size()));
            }
        }
        return new ValidatedRequest(query, List.copyOf(sanitizedHistory), preferredCategory.isEmpty() ? null : preferredCategory, maxBudgetFen);
    }

    private ObjectNode buildInitialRequest(ValidatedRequest req) {
            String system = ADVISOR_PROMPT
            + "\n你是二手数码买家选机与验机比价顾问（只读比价与验机建议，不代买家下单或改价）。"
            + "\n你有 4 个只读工具："
            + "1) get_catalog_summary：查看平台支持的品类与品牌；"
            + "2) search_active_listings：按可选品类/关键词/最高预算（分）检索平台当前在售（ON_SALE）的商品；"
            + "3) get_mock_quote：按严格条件查询近 90 天同款同成色成交行情（中位价/Q25/Q75/成交条数）；"
            + "4) get_price_factors：查询同款 SKU 在不同成色与瑕疵档位下的行情差价。"
            + "\n工作流程：首轮建议调用 get_catalog_summary 与 search_active_listings 获取真实在售商品，再针对重点候选调用 get_mock_quote（必要时调用 get_price_factors）比价。"
            + "预算限制：最多 3 轮工具调用、最多执行 8 次工具调用。"
            + "\n输出硬性规范：工具调用完成后，只输出严格 JSON 对象："
            + "{\"reply\":\"20–320字自然简洁的中文导购建议（不要提及模拟样本等内部词）\",\"recommendations\":[{\"listingId\":\"必须逐字来自search_active_listings的真实listingId\",\"reason\":\"10–140字推荐理由\",\"inspectionChecklist\":[\"线下验机要点1\",\"线下验机要点2\",\"线下验机要点3\"]}],\"followUpQuestions\":[\"追问建议1\",\"追问建议2\"]}。"
            + "严禁编造任何未在 search_active_listings 中出现的 listingId；商品价格与行情分位数由后端按工具结果回填，严禁使用“保证成交/稳赚/官方质保/假一赔十/绝对无瑕”等承诺词；最多推荐 3 件。";

        var body = json.createObjectNode();
        body.put("max_tokens", 2048);
        var messages = body.putArray("messages");
        messages.addObject().put("role", "system").put("content", system);
        for (var turn : req.history()) {
            messages.addObject().put("role", turn.role()).put("content", turn.content());
        }
        var userPrompt = new StringBuilder(req.query());
        if (req.preferredCategory() != null || req.maxBudgetFen() != null) {
            userPrompt.append("\n[买家附加筛选条件]");
            if (req.preferredCategory() != null) {
                userPrompt.append(" 偏好品类=").append(req.preferredCategory());
            }
            if (req.maxBudgetFen() != null) {
                userPrompt.append(" 最高预算=¥").append(DraftRules.roundYuan(req.maxBudgetFen()))
                    .append("（").append(req.maxBudgetFen()).append("分）");
            }
        }
        messages.addObject().put("role", "user").put("content", userPrompt.toString());

        var tools = json.createArrayNode()
            .add(catalogSummaryTool())
            .add(searchListingsTool())
            .add(matchTool(TOOL_MOCK_QUOTE, "只读查询同款同成色近期成交行情统计（中位价、Q25、Q75、成交条数），用于判断在售商品性价比。"))
            .add(matchTool(TOOL_PRICE_FACTORS, "只读查询同款 SKU 在不同成色与瑕疵档位下的行情中位价梯度与差价幅度。"));
        body.set("tools", tools);
        body.put("tool_choice", "auto");
        return body;
    }

    private ObjectNode catalogSummaryTool() {
        var tool = json.createObjectNode().put("type", "function");
        var fn = tool.putObject("function");
        fn.put("name", TOOL_CATALOG_SUMMARY)
            .put("description", "只读获取平台当前字典版本及支持的品类（phone/laptop/pad）、品牌与 SKU 数量概览。");
        fn.putObject("parameters").put("type", "object").put("additionalProperties", false).putObject("properties");
        return tool;
    }

    private ObjectNode searchListingsTool() {
        var tool = json.createObjectNode().put("type", "function");
        var fn = tool.putObject("function");
        fn.put("name", TOOL_SEARCH_LISTINGS)
            .put("description", "只读检索当前平台真实在售（ON_SALE）商品，按发布时间倒序返回候选列表，不含卖家隐私。");
        var params = fn.putObject("parameters").put("type", "object").put("additionalProperties", false);
        var props = params.putObject("properties");
        props.putObject("category").put("type", "string").put("description", "可选品类：phone、laptop 或 pad")
            .putArray("enum").add("phone").add("laptop").add("pad");
        props.putObject("keyword").put("type", "string").put("description", "可选机型/品牌/配置关键词，不超过 100 字");
        props.putObject("maxPriceFen").put("type", "integer").put("description", "可选最高价格（人民币分，如 5000 元传 500000）");
        props.putObject("limit").put("type", "integer").put("description", "可选返回条数，1–15，默认 10");
        return tool;
    }

    private ObjectNode matchTool(String name, String description) {
        var tool = json.createObjectNode().put("type", "function");
        var fn = tool.putObject("function");
        fn.put("name", name).put("description", description);
        var params = fn.putObject("parameters").put("type", "object").put("additionalProperties", false);
        var props = params.putObject("properties");
        props.putObject("catalogVersion").put("type", "string").put("description", "字典版本，来自 get_catalog_summary");
        props.putObject("category").put("type", "string").putArray("enum").add("phone").add("laptop").add("pad");
        props.putObject("skuId").put("type", "string").put("description", "商品 SKU ID，来自在售商品候选");
        props.putObject("condition").put("type", "string").put("description", "成色选项 ID，来自在售商品候选的 conditionId");
        props.putObject("defectGroup").put("type", "string").putArray("enum").add("NONE").add("COSMETIC").add("STRUCTURAL").add("FUNCTIONAL");
        params.putArray("required").add("catalogVersion").add("category").add("skuId").add("condition").add("defectGroup");
        return tool;
    }

    private List<ValidatedToolCall> validateToolCalls(JsonNode calls) {
        var result = new ArrayList<ValidatedToolCall>();
        for (var call : calls) {
            String type = call.path("type").asText();
            String callId = call.path("id").asText();
            String name = call.path("function").path("name").asText();
            String rawArgs = call.path("function").path("arguments").asText("{}");
            if (!"function".equals(type) || !ALLOWED_TOOLS.contains(name)
                || !callId.matches("[A-Za-z0-9_.:-]{1,128}")) {
                throw new ModelFailure("TOOL_INVALID_CALL");
            }
            Object parsedArgs = parseToolArgs(name, rawArgs);
            result.add(new ValidatedToolCall(callId, name, parsedArgs));
        }
        return result;
    }

    private Object parseToolArgs(String toolName, String rawArgs) {
        try {
            String trimmed = rawArgs == null || rawArgs.isBlank() ? "{}" : rawArgs.strip();
            var node = json.readTree(trimmed);
            if (node == null || !node.isObject()) throw new ModelFailure("TOOL_ARGUMENT_MISMATCH");
            return switch (toolName) {
                case TOOL_CATALOG_SUMMARY -> {
                    if (!node.isEmpty()) throw new ModelFailure("TOOL_ARGUMENT_MISMATCH");
                    yield Map.of();
                }
                case TOOL_SEARCH_LISTINGS -> parseSearchArgs(node);
                case TOOL_MOCK_QUOTE, TOOL_PRICE_FACTORS -> parseMatchArgs(node);
                default -> throw new ModelFailure("TOOL_INVALID_CALL");
            };
        } catch (ModelFailure expected) {
            throw expected;
        } catch (Exception invalid) {
            throw new ModelFailure("TOOL_ARGUMENT_MISMATCH");
        }
    }

    private MarketSearchRequest parseSearchArgs(JsonNode node) {
        var allowedKeys = Set.of("category", "keyword", "maxPriceFen", "limit");
        var iter = node.fieldNames();
        while (iter.hasNext()) {
            if (!allowedKeys.contains(iter.next())) throw new ModelFailure("TOOL_ARGUMENT_MISMATCH");
        }
        String category = null;
        if (node.has("category") && !node.get("category").isNull()) {
            if (!node.get("category").isTextual()) throw new ModelFailure("TOOL_ARGUMENT_MISMATCH");
            String c = node.get("category").asText().strip();
            if (!c.isEmpty()) {
                if (!ALLOWED_CATEGORIES.contains(c)) throw new ModelFailure("TOOL_ARGUMENT_MISMATCH");
                category = c;
            }
        }
        String keyword = null;
        if (node.has("keyword") && !node.get("keyword").isNull()) {
            if (!node.get("keyword").isTextual()) throw new ModelFailure("TOOL_ARGUMENT_MISMATCH");
            String k = node.get("keyword").asText().strip();
            if (k.length() > 100) throw new ModelFailure("TOOL_ARGUMENT_MISMATCH");
            if (!k.isEmpty()) keyword = k;
        }
        Long maxPriceFen = null;
        if (node.has("maxPriceFen") && !node.get("maxPriceFen").isNull()) {
            if (!node.get("maxPriceFen").isIntegralNumber()) throw new ModelFailure("TOOL_ARGUMENT_MISMATCH");
            long v = node.get("maxPriceFen").asLong();
            if (v < 1 || v > 100_000_000L) throw new ModelFailure("TOOL_ARGUMENT_MISMATCH");
            maxPriceFen = v;
        }
        Integer limit = 10;
        if (node.has("limit") && !node.get("limit").isNull()) {
            if (!node.get("limit").isIntegralNumber()) throw new ModelFailure("TOOL_ARGUMENT_MISMATCH");
            int l = node.get("limit").asInt();
            if (l < 1) throw new ModelFailure("TOOL_ARGUMENT_MISMATCH");
            limit = Math.min(l, 15);
        }
        return new MarketSearchRequest(category, keyword, maxPriceFen, limit);
    }

    private Match parseMatchArgs(JsonNode node) throws JsonProcessingException {
        var match = json.treeToValue(node, Match.class);
        if (match == null
            || match.catalogVersion() == null || match.catalogVersion().isBlank()
            || match.category() == null || !ALLOWED_CATEGORIES.contains(match.category())
            || match.skuId() == null || match.skuId().isBlank()
            || match.condition() == null || match.condition().isBlank()
            || match.defectGroup() == null || !ALLOWED_DEFECT_GROUPS.contains(match.defectGroup())) {
            throw new ModelFailure("TOOL_ARGUMENT_MISMATCH");
        }
        return match;
    }

    private Object executeTool(ValidatedToolCall call, RunState state, String requestId) {
        long t0 = System.nanoTime();
        switch (call.toolName()) {
            case TOOL_CATALOG_SUMMARY -> {
                var brief = state.catalogSummary != null ? state.catalogSummary : trade.catalogSummary(requestId);
                state.catalogSummary = brief;
                long ms = elapsedMs(t0);
                state.traceSteps.add(new ToolStep(TOOL_CATALOG_SUMMARY, summarizeCatalog(brief), "OK", ms));
                LOG.info("requestId={} event=advisor_tool_called tool={} status=OK elapsedMs={}", requestId, TOOL_CATALOG_SUMMARY, ms);
                return brief;
            }
            case TOOL_SEARCH_LISTINGS -> {
                var req = (MarketSearchRequest) call.args();
                var list = trade.searchMarket(req, requestId);
                state.searchCalled = true;
                for (var c : list) state.seenCandidates.put(c.listingId(), c);
                long ms = elapsedMs(t0);
                state.traceSteps.add(new ToolStep(TOOL_SEARCH_LISTINGS, summarizeSearch(req, list.size()), "OK", ms));
                LOG.info("requestId={} event=advisor_tool_called tool={} status=OK count={} elapsedMs={}", requestId, TOOL_SEARCH_LISTINGS, list.size(), ms);
                return list;
            }
            case TOOL_MOCK_QUOTE -> {
                var match = (Match) call.args();
                try {
                    var quote = state.quoteCache.containsKey(match) ? state.quoteCache.get(match) : trade.quote(match, requestId);
                    state.quoteCache.put(match, quote);
                    long ms = elapsedMs(t0);
                    state.traceSteps.add(new ToolStep(TOOL_MOCK_QUOTE, summarizeQuote(match, quote), "OK", ms));
                    LOG.info("requestId={} event=advisor_tool_called tool={} status=OK skuId={} elapsedMs={}", requestId, TOOL_MOCK_QUOTE, match.skuId(), ms);
                    return quote;
                } catch (SelectionRejected invalid) {
                    throw new ModelFailure("TOOL_ARGUMENT_MISMATCH");
                }
            }
            case TOOL_PRICE_FACTORS -> {
                var match = (Match) call.args();
                try {
                    var factors = state.factorCache.containsKey(match) ? state.factorCache.get(match) : trade.priceFactors(match, requestId);
                    state.factorCache.put(match, factors);
                    long ms = elapsedMs(t0);
                    state.traceSteps.add(new ToolStep(TOOL_PRICE_FACTORS, summarizeFactors(match, factors), "OK", ms));
                    LOG.info("requestId={} event=advisor_tool_called tool={} status=OK skuId={} elapsedMs={}", requestId, TOOL_PRICE_FACTORS, match.skuId(), ms);
                    return factors;
                } catch (SelectionRejected invalid) {
                    throw new ModelFailure("TOOL_ARGUMENT_MISMATCH");
                }
            }
            default -> throw new ModelFailure("TOOL_INVALID_CALL");
        }
    }

    private GroundedOutput validateAndGround(String rawContent, RunState state, String requestId) throws JsonProcessingException {
        String content = stripCodeFence(rawContent);
        if (content.isEmpty()) throw new ModelFailure("ADVISOR_OUTPUT_INVALID");
        var root = json.readTree(content);
        if (root == null || !root.isObject() || !root.path("reply").isTextual()) {
            throw new ModelFailure("ADVISOR_OUTPUT_INVALID");
        }
        String reply = root.path("reply").asText().strip();
        if (reply.length() < 10 || reply.length() > 600 || containsForbiddenPromise(reply)) {
            throw new ModelFailure("ADVISOR_OUTPUT_INVALID");
        }

        boolean hasRecs = root.has("recommendations");
        boolean hasIds = root.has("recommendedListingIds");
        if (!hasRecs && !hasIds) {
            throw new ModelFailure("ADVISOR_OUTPUT_INVALID");
        }

        var draftItems = new ArrayList<ModelRecDraft>();
        var usedIds = new LinkedHashSet<String>();
        if (hasRecs) {
            var recsNode = root.get("recommendations");
            if (!recsNode.isArray()) throw new ModelFailure("ADVISOR_OUTPUT_INVALID");
            for (var item : recsNode) {
                if (!item.isObject() || !item.path("listingId").isTextual()) {
                    throw new ModelFailure("ADVISOR_OUTPUT_INVALID");
                }
                String listingId = item.path("listingId").asText().strip();
                if (listingId.isEmpty() || !state.seenCandidates.containsKey(listingId)) {
                    LOG.warn("requestId={} event=advisor_hallucination_rejected listingId={}", requestId, listingId);
                    throw new ModelFailure("HALLUCINATED_LISTING_ID");
                }
                if (!usedIds.add(listingId) || draftItems.size() >= MAX_RECOMMENDATIONS) continue;
                String reason = item.path("reason").isTextual() ? item.path("reason").asText().strip() : "";
                if (containsForbiddenPromise(reason)) throw new ModelFailure("ADVISOR_OUTPUT_INVALID");
                var checklist = new ArrayList<String>();
                var clNode = item.path("inspectionChecklist");
                if (clNode.isArray()) {
                    for (var step : clNode) {
                        if (step.isTextual()) {
                            String s = step.asText().strip();
                            if (s.length() >= 4 && s.length() <= 100 && !containsForbiddenPromise(s)) {
                                checklist.add(s);
                            }
                        }
                    }
                }
                draftItems.add(new ModelRecDraft(listingId, reason, checklist));
            }
        } else {
            var idsNode = root.get("recommendedListingIds");
            if (!idsNode.isArray()) throw new ModelFailure("ADVISOR_OUTPUT_INVALID");
            for (var idNode : idsNode) {
                if (!idNode.isTextual()) throw new ModelFailure("ADVISOR_OUTPUT_INVALID");
                String listingId = idNode.asText().strip();
                if (listingId.isEmpty() || !state.seenCandidates.containsKey(listingId)) {
                    LOG.warn("requestId={} event=advisor_hallucination_rejected listingId={}", requestId, listingId);
                    throw new ModelFailure("HALLUCINATED_LISTING_ID");
                }
                if (!usedIds.add(listingId) || draftItems.size() >= MAX_RECOMMENDATIONS) continue;
                draftItems.add(new ModelRecDraft(listingId, "", List.of()));
            }
        }

        // Backfill EVERY recommendation authoritatively from trade tool outputs.
        var recommendations = new ArrayList<AdvisorRecommendation>();
        for (var draft : draftItems) {
            var candidate = state.seenCandidates.get(draft.listingId());
            var quote = ensureQuoteForCandidate(candidate, state, requestId);
            var verdict = evaluateValue(candidate.priceFen(), quote);
            var riskAlerts = buildRiskAlerts(candidate, quote);
            var checklist = mergeChecklist(draft.checklist(), candidate);
            String reason = (draft.reason().length() >= 8 && draft.reason().length() <= 220)
                ? draft.reason()
                : buildDeterministicReason(candidate, quote, verdict);
            recommendations.add(new AdvisorRecommendation(
                candidate.listingId(),
                candidate.category(),
                candidate.title(),
                candidate.priceFen(),
                quote != null ? quote.medianFen() : null,
                quote != null ? quote.q25Fen() : null,
                quote != null ? quote.q75Fen() : null,
                quote != null ? quote.count() : 0,
                verdict.verdict(),
                verdict.badge(),
                reason,
                riskAlerts,
                checklist
            ));
        }

        var followUps = new ArrayList<String>();
        var fqNode = root.path("followUpQuestions");
        if (fqNode.isArray()) {
            for (var q : fqNode) {
                if (q.isTextual()) {
                    String s = q.asText().strip();
                    if (s.length() >= 2 && s.length() <= 60 && !containsForbiddenPromise(s) && !followUps.contains(s)) {
                        followUps.add(s);
                    }
                }
                if (followUps.size() >= 3) break;
            }
        }
        if (followUps.isEmpty()) {
            followUps.addAll(defaultFollowUps(recommendations.isEmpty() ? null : recommendations.getFirst().category()));
        }

        return new GroundedOutput(reply, List.copyOf(recommendations), List.copyOf(followUps));
    }

    private AdvisorResponse ruleBasedFallback(ValidatedRequest req, RunState state, String requestId, String reason, long start) {
        var intent = parseIntent(req);
        ensureCatalogSummary(state, requestId);

        boolean relaxed = false;
        if (state.seenCandidates.isEmpty()) {
            var initialReq = new MarketSearchRequest(intent.category(), intent.keyword(), intent.maxBudgetFen(), 10);
            var found = searchAndTrace(initialReq, state, requestId);
            if (found.isEmpty() && intent.keyword() != null) {
                relaxed = true;
                found = searchAndTrace(new MarketSearchRequest(intent.category(), null, intent.maxBudgetFen(), 10), state, requestId);
            }
            if (found.isEmpty() && intent.maxBudgetFen() != null) {
                relaxed = true;
                found = searchAndTrace(new MarketSearchRequest(intent.category(), null, null, 10), state, requestId);
            }
            if (found.isEmpty() && intent.category() != null) {
                relaxed = true;
                searchAndTrace(new MarketSearchRequest(null, null, null, 10), state, requestId);
            }
        }

        var candidates = new ArrayList<>(state.seenCandidates.values());
        candidates.sort(Comparator.comparingDouble((MarketCandidate c) -> -preRankScore(c, intent))
            .thenComparingLong(MarketCandidate::priceFen));

        var shortlisted = candidates.subList(0, Math.min(MAX_RECOMMENDATIONS, candidates.size()));
        var scored = new ArrayList<ScoredCandidate>();
        for (var candidate : shortlisted) {
            var quote = ensureQuoteForCandidate(candidate, state, requestId);
            double score = finalScore(candidate, quote, intent);
            scored.add(new ScoredCandidate(candidate, quote, score));
        }
        scored.sort(Comparator.comparingDouble((ScoredCandidate sc) -> -sc.score())
            .thenComparingLong(sc -> sc.candidate().priceFen()));

        var recommendations = new ArrayList<AdvisorRecommendation>();
        for (var sc : scored) {
            var c = sc.candidate();
            var q = sc.quote();
            var verdict = evaluateValue(c.priceFen(), q);
            recommendations.add(new AdvisorRecommendation(
                c.listingId(),
                c.category(),
                c.title(),
                c.priceFen(),
                q != null ? q.medianFen() : null,
                q != null ? q.q25Fen() : null,
                q != null ? q.q75Fen() : null,
                q != null ? q.count() : 0,
                verdict.verdict(),
                verdict.badge(),
                buildDeterministicReason(c, q, verdict),
                buildRiskAlerts(c, q),
                buildChecklist(c)
            ));
        }

        String reply = buildRuleReply(intent, candidates.size(), recommendations, relaxed);
        var followUps = defaultFollowUps(intent.category() != null ? intent.category()
            : (recommendations.isEmpty() ? null : recommendations.getFirst().category()));

        trace(requestId, "RULE_BASED", reason, start);
        return new AdvisorResponse(
            reply, List.copyOf(recommendations), followUps,
            "RULE_BASED", "智能比价", reason,
            requestId, model.model(), ADVISOR_PROMPT,
            List.copyOf(state.traceSteps)
        );
    }

    private CatalogBrief ensureCatalogSummary(RunState state, String requestId) {
        if (state.catalogSummary != null) return state.catalogSummary;
        long t0 = System.nanoTime();
        var brief = trade.catalogSummary(requestId);
        state.catalogSummary = brief;
        state.traceSteps.add(new ToolStep(TOOL_CATALOG_SUMMARY, summarizeCatalog(brief), "OK", elapsedMs(t0)));
        return brief;
    }

    private List<MarketCandidate> searchAndTrace(MarketSearchRequest req, RunState state, String requestId) {
        long t0 = System.nanoTime();
        var list = trade.searchMarket(req, requestId);
        state.searchCalled = true;
        for (var c : list) state.seenCandidates.put(c.listingId(), c);
        state.traceSteps.add(new ToolStep(TOOL_SEARCH_LISTINGS, summarizeSearch(req, list.size()), "OK", elapsedMs(t0)));
        return list;
    }

    private Quote ensureQuoteForCandidate(MarketCandidate candidate, RunState state, String requestId) {
        if (candidate.conditionId() == null || candidate.conditionId().isBlank()) return null;
        var brief = ensureCatalogSummary(state, requestId);
        String defectGroup = (candidate.defectGroup() == null || candidate.defectGroup().isBlank())
            ? "NONE" : candidate.defectGroup();
        var match = new Match(brief.version(), candidate.category(), candidate.skuId(), candidate.conditionId(), defectGroup);
        if (state.quoteCache.containsKey(match)) return state.quoteCache.get(match);
        long t0 = System.nanoTime();
        try {
            var quote = trade.quote(match, requestId);
            state.quoteCache.put(match, quote);
            state.traceSteps.add(new ToolStep(TOOL_MOCK_QUOTE, summarizeQuote(match, quote), "OK", elapsedMs(t0)));
            return quote;
        } catch (ApiException | SelectionRejected degraded) {
            state.traceSteps.add(new ToolStep(TOOL_MOCK_QUOTE, "近期行情比价暂不可用（" + candidate.skuId() + "），已忽略", "DEGRADED", elapsedMs(t0)));
            return null;
        }
    }

    static ParsedIntent parseIntent(ValidatedRequest req) {
        String query = req.query();
        String lower = query.toLowerCase(Locale.ROOT);

        String category = req.preferredCategory();
        String keyword = null;
        for (var cue : BRAND_CUES) {
            if (lower.contains(cue.trigger())) {
                keyword = cue.keyword();
                if (category == null && cue.impliedCategory() != null) {
                    category = cue.impliedCategory();
                }
                break;
            }
        }
        if (category == null) {
            category = detectCategory(lower);
        }

        Long maxBudgetFen = req.maxBudgetFen() != null ? req.maxBudgetFen() : parseBudgetFen(query);

        // Gently inherit category/budget from the latest user turn only when current turn omitted them.
        if ((category == null || maxBudgetFen == null) && !req.history().isEmpty()) {
            for (int i = req.history().size() - 1; i >= 0; i--) {
                var turn = req.history().get(i);
                if (!"user".equals(turn.role())) continue;
                if (category == null) category = detectCategory(turn.content().toLowerCase(Locale.ROOT));
                if (maxBudgetFen == null) maxBudgetFen = parseBudgetFen(turn.content());
                break;
            }
        }

        boolean preferNoDefect = lower.contains("无瑕") || lower.contains("无明显瑕疵") || lower.contains("完好")
            || lower.contains("近新") || lower.contains("成色好") || lower.contains("无磕碰");
        boolean preferOfficeDev = lower.contains("办公") || lower.contains("开发") || lower.contains("编程")
            || lower.contains("写代码") || lower.contains("轻薄") || lower.contains("便携") || lower.contains("出差");
        boolean preferGaming = lower.contains("游戏") || lower.contains("独显") || lower.contains("rtx")
            || lower.contains("3a") || lower.contains("剪辑") || lower.contains("渲染");
        boolean preferStylus = lower.contains("手写笔") || lower.contains("pencil") || lower.contains("二代笔");
        boolean preferKeyboard = lower.contains("键盘") || lower.contains("键盘套");

        return new ParsedIntent(category, keyword, maxBudgetFen, preferNoDefect, preferOfficeDev, preferGaming, preferStylus, preferKeyboard);
    }

    private static String detectCategory(String lower) {
        if (lower.contains("平板") || lower.contains("ipad") || lower.contains("matepad") || lower.contains("手写笔")) {
            return "pad";
        }
        if (lower.contains("笔记本") || lower.contains("电脑") || lower.contains("轻薄本") || lower.contains("游戏本")
            || lower.contains("办公本") || lower.contains("macbook") || lower.contains("thinkpad")
            || lower.contains("拯救者") || lower.contains("小新") || lower.contains("rog") || lower.contains("魔霸")
            || lower.contains("天选") || lower.contains("暗影精灵") || lower.contains("战66") || lower.contains("xps")
            || lower.contains("alienware") || lower.contains("外星人") || lower.contains("办公") || lower.contains("开发")) {
            return "laptop";
        }
        if (lower.contains("手机") || lower.contains("iphone") || lower.contains("pixel") || lower.contains("mate 80")
            || lower.contains("mate80") || lower.contains("pura") || lower.contains("magic")
            || lower.contains("小米") || lower.contains("xiaomi") || lower.contains("vivo") || lower.contains("oppo")
            || lower.contains("find x")) {
            return "phone";
        }
        return null;
    }

    static Long parseBudgetFen(String query) {
        var wan = BUDGET_WAN_PATTERN.matcher(query);
        if (wan.find()) {
            long yuan = new BigDecimal(wan.group(1)).multiply(BigDecimal.valueOf(10000))
                .setScale(0, RoundingMode.HALF_UP).longValue();
            if (yuan >= 500 && yuan <= 100000) return yuan * 100L;
        }
        var k = BUDGET_K_PATTERN.matcher(query);
        if (k.find()) {
            long yuan = new BigDecimal(k.group(1)).multiply(BigDecimal.valueOf(1000))
                .setScale(0, RoundingMode.HALF_UP).longValue();
            if (yuan >= 500 && yuan <= 100000) return yuan * 100L;
        }
        for (var pattern : List.of(BUDGET_PREFIX_PATTERN, BUDGET_SUFFIX_PATTERN)) {
            var m = pattern.matcher(query);
            if (m.find()) {
                try {
                    long yuan = Long.parseLong(m.group(1));
                    if (yuan >= 500 && yuan <= 100000) return yuan * 100L;
                } catch (NumberFormatException ignored) {}
            }
        }
        var bare = BUDGET_BARE_PATTERN.matcher(query);
        while (bare.find()) {
            try {
                long yuan = Long.parseLong(bare.group(1));
                if (yuan >= 1000 && yuan <= 50000 && yuan != 1024 && yuan != 2048
                    && (yuan < 2020 || yuan > 2030)) {
                    return yuan * 100L;
                }
            } catch (NumberFormatException ignored) {}
        }
        return null;
    }

    private static double preRankScore(MarketCandidate c, ParsedIntent intent) {
        double score = 0.0;
        if (intent.category() != null && intent.category().equals(c.category())) score += 25.0;
        if (intent.maxBudgetFen() != null && c.priceFen() <= intent.maxBudgetFen()) score += 20.0;
        if (intent.preferNoDefect()) {
            score += "NONE".equals(c.defectGroup()) ? 30.0 : -15.0;
        } else if ("NONE".equals(c.defectGroup())) {
            score += 6.0;
        }
        if (c.conditionId() != null && c.conditionId().endsWith(".like_new")) score += 8.0;
        else if (c.conditionId() != null && c.conditionId().endsWith(".light")) score += 4.0;

        String combined = (c.skuLabel() + " " + c.title()).toLowerCase(Locale.ROOT);
        if (intent.preferOfficeDev() && "laptop".equals(c.category())) {
            if (combined.contains("macbook") || combined.contains("thinkpad") || combined.contains("小新")
                || combined.contains("xps") || combined.contains("战66")) {
                score += 18.0;
            }
        }
        if (intent.preferGaming() && "laptop".equals(c.category())) {
            if (combined.contains("rtx") || combined.contains("拯救者") || combined.contains("rog")
                || combined.contains("天选") || combined.contains("暗影精灵") || combined.contains("alienware")) {
                score += 18.0;
            }
        }
        if (intent.preferStylus() && c.accessoryLabels() != null && c.accessoryLabels().stream().anyMatch(a -> a.contains("手写笔"))) {
            score += 22.0;
        }
        if (intent.preferKeyboard() && "pad".equals(c.category()) && c.accessoryLabels() != null
            && c.accessoryLabels().stream().anyMatch(a -> a.contains("键盘"))) {
            score += 22.0;
        }
        if (c.unknownLabels() != null) score -= c.unknownLabels().size() * 2.0;
        return score;
    }

    private static double finalScore(MarketCandidate c, Quote quote, ParsedIntent intent) {
        double score = preRankScore(c, intent);
        if (quote != null && quote.count() >= 5 && quote.medianFen() != null && quote.medianFen() > 0) {
            double discountRatio = (quote.medianFen() - c.priceFen()) / (double) quote.medianFen();
            score += discountRatio * 100.0;
            if (quote.q25Fen() != null && c.priceFen() < quote.q25Fen()) score += 15.0;
            else if (quote.q75Fen() != null && c.priceFen() > quote.q75Fen()) score -= 12.0;
        }
        return score;
    }

    static ValueEvaluation evaluateValue(long priceFen, Quote quote) {
        if (quote == null || quote.count() < 5 || quote.medianFen() == null || quote.q25Fen() == null || quote.q75Fen() == null) {
            return new ValueEvaluation("暂无行情基准", "暂无行情均价");
        }
        long diffFen = priceFen - quote.medianFen();
        long absDiffYuan = DraftRules.roundYuan(Math.abs(diffFen));
        if (priceFen < quote.q25Fen()) {
            String badge = absDiffYuan > 0 ? "低于行情 ¥" + absDiffYuan + " · 超值捡漏" : "低于下四分位 · 超值捡漏";
            return new ValueEvaluation("超值捡漏", badge);
        }
        if (priceFen <= quote.q75Fen()) {
            String badge;
            if (diffFen < 0 && absDiffYuan > 0) badge = "低于中位价 ¥" + absDiffYuan + " · 价格合理";
            else if (diffFen > 0 && absDiffYuan > 0) badge = "高于中位价 ¥" + absDiffYuan + " · 价格合理";
            else badge = "贴近行情中位价 · 价格合理";
            return new ValueEvaluation("价格合理", badge);
        }
        String badge = absDiffYuan > 0 ? "高于行情 ¥" + absDiffYuan + " · 略高于行情" : "高于上四分位 · 略高于行情";
        return new ValueEvaluation("略高于行情", badge);
    }

    private static List<String> buildRiskAlerts(MarketCandidate c, Quote quote) {
        var alerts = new ArrayList<String>();
        if (c.defectLabels() != null) {
            for (String defect : c.defectLabels()) {
                alerts.add("已披露瑕疵：" + defect);
            }
        }
        if (c.unknownLabels() != null) {
            for (String unknown : c.unknownLabels()) {
                alerts.add("未核实项：" + unknown + "（务必现场复测）");
            }
        }
        if (c.accessoryLabels() == null || c.accessoryLabels().isEmpty()) {
            alerts.add("无附带配件（单机出售）");
        }
        if (quote != null && quote.count() >= 5 && quote.q75Fen() != null && c.priceFen() > quote.q75Fen()) {
            alerts.add("挂牌价略高于近期行情区间，建议酌情沟通议价");
        } else if (quote == null || quote.count() < 5 || quote.medianFen() == null) {
            alerts.add("同配置近期成交记录较少，暂无行情均价参考");
        }
        return List.copyOf(alerts);
    }

    private static List<String> buildChecklist(MarketCandidate c) {
        var items = new LinkedHashSet<String>();
        if (c.defectLabels() != null) {
            for (String defect : c.defectLabels()) {
                if (defect.contains("屏幕划痕")) items.add("强光息屏与纯白背景核查屏幕划痕深度及触控断触");
                else if (defect.contains("边框磕碰")) items.add("重点检查边框磕碰处是否机身变形、中框开胶或按键卡滞");
                else if (defect.contains("摄像头故障")) items.add("逐一测试主摄/超广角/长焦/前置对焦、防抖及录像收音");
                else if (defect.contains("外壳划痕")) items.add("核查外壳划痕附近是否伴随凹陷变形或接口松动");
                else if (defect.contains("屏幕亮点")) items.add("使用纯黑/纯白/红绿蓝纯色图复测屏幕亮点数量与位置");
                else if (defect.contains("转轴松动")) items.add("多次单手开合屏幕检查转轴阻尼、异响及屏线闪烁");
                else items.add("现场复核卖家披露瑕疵「" + defect + "」的实际影响程度");
            }
        }
        if (c.unknownLabels() != null) {
            for (String u : c.unknownLabels()) {
                if (u.contains("电池")) items.add("现场核对电池健康容量与循环次数，观察快充及掉电表现");
                else if (u.contains("维修")) items.add("检查底部螺丝、机身缝隙与部件历史记录，核实是否拆修");
                else if (u.contains("续航")) items.add("拔掉电源播放视频或轻载运行 10 分钟，实测掉电速度");
                else if (u.contains("键盘")) items.add("打开记事本逐键敲击测试键盘手感、连击、背光与触控板");
            }
        }
        switch (c.category()) {
            case "phone" -> {
                items.add("核对序列号/IMEI 并查验爱思或系统验机报告、原彩显示与生物解锁");
                items.add("实测电池健康、气密性（卡托胶圈）、听筒扬声器与通话信号");
                items.add("当面确认已退出云账号并关闭查找设备，排除激活锁风险");
            }
            case "laptop" -> {
                items.add("纯色屏检查坏点与漏光，测试转轴阻尼及全键盘/触控板响应");
                items.add("运行 5–10 分钟烤机负载观察风扇异响温控，核对 CPU/显卡/内存/硬盘通电时长");
                items.add("逐一测试 Type-C/USB/HDMI 接口充电传输，确认系统无账号锁与 BitLocker");
            }
            case "pad" -> {
                items.add("沿屏幕边缘画线测试全屏触控与断触，平放桌面检查机身是否弯折");
                items.add("测试手写笔磁吸配对充电、书写延迟及外接键盘触点（如支持）");
                items.add("核对序列号、电池循环与摄像头扬声器，确认已退出云账号关闭查找");
            }
            default -> items.add("核对机身序列号、核心硬件参数与外观状态，确认账号已彻底解绑");
        }
        if (c.accessoryLabels() != null && !c.accessoryLabels().isEmpty()) {
            items.add("当面清点附带配件（" + String.join("、", c.accessoryLabels()) + "）并通电试测");
        }
        return items.stream().limit(6).toList();
    }

    private static List<String> mergeChecklist(List<String> modelItems, MarketCandidate c) {
        var merged = new LinkedHashSet<String>();
        var baseline = buildChecklist(c);
        // Always retain defect & unknown checks first if model omitted them.
        if (c.defectLabels() != null && !c.defectLabels().isEmpty() && !baseline.isEmpty()) {
            merged.add(baseline.getFirst());
        }
        for (String item : modelItems) {
            if (merged.size() >= 6) break;
            merged.add(item);
        }
        for (String item : baseline) {
            if (merged.size() >= 5) break;
            merged.add(item);
        }
        return List.copyOf(merged);
    }

    private static String buildDeterministicReason(MarketCandidate c, Quote quote, ValueEvaluation verdict) {
        var sb = new StringBuilder();
        sb.append("当前在售 ").append(c.skuLabel());
        if (c.conditionLabel() != null && !c.conditionLabel().isBlank()) {
            sb.append("，成色「").append(c.conditionLabel()).append("」");
        }
        if (c.defectLabels() == null || c.defectLabels().isEmpty()) {
            sb.append("、未披露明显瑕疵");
        } else {
            sb.append("、已披露").append(String.join("、", c.defectLabels()));
        }
        if (quote != null && quote.count() >= 5 && quote.medianFen() != null) {
            sb.append("；挂牌 ¥").append(DraftRules.formatYuan(c.priceFen()))
                .append("，近期行情均价 ¥").append(DraftRules.formatYuan(quote.medianFen()))
                .append("（").append(verdict.verdict()).append("）");
        } else {
            sb.append("；挂牌 ¥").append(DraftRules.formatYuan(c.priceFen())).append("，近期成交记录较少，建议结合成色综合评估");
        }
        sb.append("。");
        return sb.toString();
    }

    private static String buildRuleReply(ParsedIntent intent, int totalFound, List<AdvisorRecommendation> recs, boolean relaxed) {
        if (recs.isEmpty()) {
            return "已检索平台当前真实在售商品，暂未找到符合条件的在售机器。建议调整品类或预算范围，或稍后再来逛逛好物列表。";
        }
        var top = recs.getFirst();
        var sb = new StringBuilder();
        if (relaxed) {
            sb.append("按原筛选条件暂未命中完全匹配的在售商品，已自动放宽条件为您从 ");
        } else {
            sb.append("已为您检索当前平台真实在售商品（命中 ");
        }
        sb.append(totalFound).append(" 件），并结合近期成交行情完成比价，精选出 ").append(recs.size()).append(" 款候选。");
        sb.append("优先推荐「").append(top.title()).append("」（挂牌 ¥").append(DraftRules.formatYuan(top.priceFen()));
        if (top.medianFen() != null) {
            sb.append("，对比近期行情 ¥").append(DraftRules.formatYuan(top.medianFen())).append(" · ").append(top.valueVerdict());
        } else {
            sb.append(" · ").append(top.valueVerdict());
        }
        sb.append("）。点击下方推荐卡可直接查看商品详情，建议交易前对照验机清单逐项核验。");
        return sb.toString();
    }

    private static List<String> defaultFollowUps(String category) {
        if ("phone".equals(category)) {
            return List.of("只看无明显瑕疵的近新在售手机", "预算放宽 500 元还有哪些手机可选？", "对比当前在售平板并列出验机重点");
        }
        if ("laptop".equals(category)) {
            return List.of("推荐适合办公开发、无明显瑕疵的笔记本", "有哪些 6000 元以内的在售笔记本？", "看看当前性价比最高的在售手机");
        }
        if ("pad".equals(category)) {
            return List.of("筛选带手写笔或键盘配件的在售平板", "看看预算 5000 内的在售手机", "推荐适合办公开发的在售笔记本");
        }
        return List.of("预算 5000 内，帮我挑一台性价比最高的在售手机", "推荐无明显瑕疵、适合办公开发的在售笔记本", "对比当前在售平板并列出验机重点");
    }

    private static boolean containsForbiddenPromise(String text) {
        if (text == null || text.isEmpty()) return false;
        for (String phrase : FORBIDDEN_PROMISES) {
            if (text.contains(phrase)) return true;
        }
        return false;
    }

    private static String stripCodeFence(String raw) {
        if (raw == null) return "";
        String s = raw.strip();
        if (s.startsWith("```") && s.endsWith("```") && s.length() >= 6) {
            int firstNewline = s.indexOf('\n');
            if (firstNewline > 0 && firstNewline < s.length() - 3) {
                return s.substring(firstNewline + 1, s.length() - 3).strip();
            }
        }
        return s;
    }

    private Duration remainingBudget(long deadlineNanos) {
        long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
        if (remainingMs <= 0) throw new ModelFailure("MODEL_TIMEOUT");
        return Duration.ofMillis(Math.min(remainingMs, model.timeout().toMillis()));
    }

    private JsonNode message(JsonNode root) {
        if (root == null || !root.path("choices").isArray() || root.path("choices").size() != 1) {
            throw new ModelFailure("MODEL_INVALID_RESPONSE");
        }
        var choice = root.path("choices").get(0);
        var message = choice.path("message");
        if (!message.isObject() || !"assistant".equals(message.path("role").asText())
            || !Set.of("stop", "tool_calls").contains(choice.path("finish_reason").asText())) {
            throw new ModelFailure("MODEL_INVALID_RESPONSE");
        }
        return message;
    }

    private static String summarizeCatalog(CatalogBrief brief) {
        int totalSkus = brief.categories().stream().mapToInt(CategoryBrief::skuCount).sum();
        return "已获取目录概览（" + brief.version() + "，" + brief.categories().size() + " 个品类 / " + totalSkus + " 个 SKU）";
    }

    private static String summarizeSearch(MarketSearchRequest req, int count) {
        var parts = new ArrayList<String>();
        if (req.category() != null && !req.category().isBlank()) parts.add("品类=" + categoryZh(req.category()));
        if (req.keyword() != null && !req.keyword().isBlank()) parts.add("关键词=" + req.keyword());
        if (req.maxPriceFen() != null) parts.add("预算≤¥" + DraftRules.roundYuan(req.maxPriceFen()));
        String cond = parts.isEmpty() ? "全部在售" : String.join("，", parts);
        return "检索在售商品（" + cond + "）→ 命中 " + count + " 件";
    }

    private static String summarizeQuote(Match match, Quote quote) {
        if (quote.medianFen() == null) {
            return "比价 " + match.skuId() + "（" + match.defectGroup() + "）→ 近期成交 " + quote.count() + " 条（不足 5 条）";
        }
        return "比价 " + match.skuId() + "（" + match.defectGroup() + "）→ 近期成交 " + quote.count()
            + " 条，中位价 ¥" + DraftRules.formatYuan(quote.medianFen())
            + "（区间 ¥" + DraftRules.formatYuan(quote.q25Fen()) + "～¥" + DraftRules.formatYuan(quote.q75Fen()) + "）";
    }

    private static String summarizeFactors(Match match, PriceFactors factors) {
        if (factors.baselineMedianFen() == null) {
            return "查询折价梯度 " + match.skuId() + " → 基准档样本不足 5 条";
        }
        return "查询折价梯度 " + match.skuId() + " → 近新无瑕基准 ¥" + DraftRules.roundYuan(factors.baselineMedianFen());
    }

    private static String categoryZh(String category) {
        return switch (category) {
            case "phone" -> "手机";
            case "laptop" -> "笔记本";
            case "pad" -> "平板";
            default -> category;
        };
    }

    private static long elapsedMs(long startNano) {
        return Math.max(0L, (System.nanoTime() - startNano) / 1_000_000L);
    }

    private void trace(String id, String source, String reason, long start) {
        LOG.info("requestId={} event=ai_result operation=advisor model={} promptVersion={} source={} reason={} elapsedMs={}",
            id, model.model(), ADVISOR_PROMPT, source, reason, elapsedMs(start));
    }

    private static final class RunState {
        CatalogBrief catalogSummary;
        final Map<String, MarketCandidate> seenCandidates = new LinkedHashMap<>();
        final Map<Match, Quote> quoteCache = new LinkedHashMap<>();
        final Map<Match, PriceFactors> factorCache = new LinkedHashMap<>();
        final List<ToolStep> traceSteps = new ArrayList<>();
        boolean searchCalled = false;
        int totalToolCalls = 0;
    }

    record ValidatedRequest(String query, List<AdvisorTurn> history, String preferredCategory, Long maxBudgetFen) {}
    record ParsedIntent(String category, String keyword, Long maxBudgetFen,
                        boolean preferNoDefect, boolean preferOfficeDev, boolean preferGaming,
                        boolean preferStylus, boolean preferKeyboard) {}
    record ValueEvaluation(String verdict, String badge) {}
    private record BrandCue(String trigger, String keyword, String impliedCategory) {}
    private record ValidatedToolCall(String callId, String toolName, Object args) {}
    private record ModelRecDraft(String listingId, String reason, List<String> checklist) {}
    private record GroundedOutput(String reply, List<AdvisorRecommendation> recommendations, List<String> followUpQuestions) {}
    private record ScoredCandidate(MarketCandidate candidate, Quote quote, double score) {}
}
