package cn.edu.idle.ai;

import cn.edu.idle.common.*;
import cn.edu.idle.common.AiContracts.*;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.*;
import org.springframework.stereotype.Service;

@Service
public class AiService {
    public static final String DRAFT_PROMPT = "draft-agent-v2";
    public static final String QUOTE_PROMPT = "quote-analyst-v3";
    public static final String AUDIT_PROMPT = "draft-audit-v1";

    private static final String TOOL_MOCK_QUOTE = "get_mock_quote";
    private static final String TOOL_PRICE_FACTORS = "get_price_factors";
    private static final String TOOL_MARKET_COMP = "get_active_market_comp";
    private static final Set<String> ALLOWED_QUOTE_TOOLS = Set.of(TOOL_MOCK_QUOTE, TOOL_PRICE_FACTORS, TOOL_MARKET_COMP);
    private static final int MAX_TOOL_ROUNDS = 2;

    private static final Logger LOG = LoggerFactory.getLogger(AiService.class);
    private final TradeClient trade;
    private final ChatModel model;
    private final ObjectMapper json;
    private final DraftValidator validator;
    private final QuoteExplanationValidator quoteValidator;
    private final long quoteBudgetMs;

    @Autowired
    public AiService(TradeClient trade, ChatModel model, ObjectMapper json,
                     @Value("${ai.quote-budget-ms:22000}") long quoteBudgetMs) {
        this.trade = trade;
        this.model = model;
        this.json = json.copy()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        this.validator = new DraftValidator(json);
        this.quoteValidator = new QuoteExplanationValidator(json);
        this.quoteBudgetMs = quoteBudgetMs;
    }

    public Draft draft(DraftRequest request, String requestId) {
        long start = System.nanoTime();
        String style = DraftRules.normalizeStyle(request.style());
        var selection = new Selection(request.category(), request.catalogVersion(), request.skuId(), request.selections());
        var facts = trade.facts(selection, requestId);
        try {
            String styleGuide = switch (style) {
                case DraftRules.STYLE_SINCERE ->
                    "风格要求（自用真诚）：严禁写成逐行冒号参数列表！标题使用自然个人转让口吻（如“个人自用 Pixel 10 12G+256G 诚心出”）；"
                    + "正文写成 2–3 段流畅自然的中文个人转让口语，自然交代爱惜程度、成色、电池/续航、全部已选瑕疵与配件，未知项自然融入正文（如“维修情况：未知，不做额外保证”），结尾欢迎沟通看细节并支持当面验机。\n"
                    + "JSON 示例：{\"title\":\"个人自用 Pixel 10 12G+256G 诚心出\",\"description\":\"自用的一台 Google Pixel 10（12 GB / 256 GB），平时使用比较爱惜，成色近新，电池健康 80%–89%。另外如实说明，维修情况：未知，不做额外保证。\\n瑕疵方面提前交代：存在屏幕划痕，介意的朋友请谨慎考虑；随机器附带数据线。\\n以上情况均按实描述，有意向欢迎随时沟通看细节，支持当面验机交易。\"}";
                case DraftRules.STYLE_CONCISE ->
                    "风格要求（极简速出）：超短 3 行高密度速览体！标题极简醒目（如“急出 Pixel 10 12G/256G”）；"
                    + "正文严格仅 3 行：第 1 行用“｜”紧凑列出设备配置参数；第 2 行用“｜”紧凑罗列成色、电池/续航、状态、未知项（保留如“维修情况：未知”）、瑕疵与配件；第 3 行一句“价格可聊，支持面交验机。”。\n"
                    + "JSON 示例：{\"title\":\"急出 Pixel 10 12G/256G\",\"description\":\"Google｜Pixel 10｜12 GB｜256 GB\\n近新｜电池健康 80%–89%｜维修情况：未知｜瑕疵：屏幕划痕｜配件：数据线\\n价格可聊，支持面交验机。\"}";
                default ->
                    "风格要求（客观参数）：结构化验机清单体！标题简洁规范（如“Pixel 10 · 12 GB / 256 GB 二手转让”）；"
                    + "正文分 3 个清晰模块【设备配置】、【成色与状态】、【瑕疵与配件】（模块内各项用“｜”分隔，未知项明确保留如“维修情况：未知”），最后一行简洁交代支持当面验机交易。冷静专业、像规范验机单。\n"
                    + "JSON 示例：{\"title\":\"Pixel 10 · 12 GB / 256 GB 二手转让\",\"description\":\"【设备配置】品牌：Google｜型号：Pixel 10｜运行内存：12 GB｜存储容量：256 GB\\n【成色与状态】成色：近新｜电池健康：80%–89%｜维修情况：未知\\n【瑕疵与配件】瑕疵：屏幕划痕｜配件：数据线\\n支持当面验机交易，核实无误后确认收货。\"}";
            };
            String system = DRAFT_PROMPT + "\n你是二手数码商品发布文案助手，输入仅为已校验的商品事实，不能发布商品。只输出 JSON 对象，字段严格为 title、description。\n"
                + styleGuide
                + "\n硬性合规护栏："
                + "1) title 长度 1–160，必须包含核心机型名「" + DraftRules.coreModelName(facts) + "」，不得虚报配置或使用「全新未拆/官翻保修/官方质保/保证无修/绝对无瑕」等夸大词；"
                + "2) description 长度 20–4000，自然流畅地覆盖事实：所有已选瑕疵标签原词必提、所有已选配件标签原词必提；"
                + "3) 所有含“未知”的字段必须明确保留“未知”或“未检测”表述，严禁出现矛盾词（如选了维修未知则严禁写无维修/未拆修）；"
                + "4) 严禁编造未勾选的配件（如无配件时严禁提充电头/原包装），严禁写包邮/保修/七天无理由等未选承诺，严禁编造电池健康100%等未选项；以上示例仅示意排版与口吻，不替代本次完整事实。";
            String user = "skuLabel=" + facts.skuLabel() + "\nstyle=" + style + " (" + DraftRules.styleLabel(style) + ")\n已校验事实：\n"
                + String.join("\n", facts.facts().stream().map(DraftValidator::line).toList());
            var body = request(system, user);
            body.set("response_format", json.createObjectNode().put("type", "json_object"));
            var message = message(model.complete(body, requestId, model.timeout()));
            if (message.path("tool_calls").size() > 0) throw new ModelFailure("UNEXPECTED_TOOL_CALL");
            var text = validator.validate(message.path("content").asText(""), facts);
            var auditHints = DraftRules.audit(facts, null, text.title(), text.description(), null, false).items();
            trace(requestId, "draft", DRAFT_PROMPT, "AI", null, start);
            return new Draft(text.title(), text.description(), "AI", "AI 文案", null,
                requestId, model.model(), DRAFT_PROMPT, style, auditHints);
        } catch (ModelFailure failure) {
            return template(facts, style, requestId, failure.getMessage(), start);
        }
    }

    private Draft template(Facts facts, String style, String requestId, String reason, long start) {
        var text = DraftRules.styledTemplate(facts, style);
        var auditHints = DraftRules.audit(facts, null, text.title(), text.description(), null, false).items();
        trace(requestId, "draft", DRAFT_PROMPT, "TEMPLATE", reason, start);
        return new Draft(text.title(), text.description(), "TEMPLATE", "智能草稿", reason,
            requestId, model.model(), DRAFT_PROMPT, style, auditHints);
    }

    public AuditResult audit(AuditRequest request, String requestId) {
        long start = System.nanoTime();
        if (request.priceFen() != null && (request.priceFen() <= 0 || request.priceFen() > 100_000_000L)) {
            throw new ApiException(400, "INVALID_PRICE", "售价必须为合法的正整数分");
        }
        var selection = new Selection(request.category(), request.catalogVersion(), request.skuId(), request.selections());
        var traceSteps = new ArrayList<ToolStep>();

        long t0 = System.nanoTime();
        var facts = trade.facts(selection, requestId);
        traceSteps.add(new ToolStep("get_facts", "已校验商品配置与状态事实（" + facts.skuLabel() + "）", "OK", elapsedMs(t0)));

        long t1 = System.nanoTime();
        var quote = trade.quote(facts.match(), requestId);
        traceSteps.add(new ToolStep(TOOL_MOCK_QUOTE, summarizeQuote(quote), "OK", elapsedMs(t1)));

        var outcome = DraftRules.audit(facts, quote, request.title(), request.description(), request.priceFen(), true);
        try {
            String system = AUDIT_PROMPT + "\n你是二手商品发布前合规自检顾问。请仅根据已完成的确定性规则核验结果，输出 1 句简短实用的中文优化建议（15–120 字）。"
                + "只输出 JSON 对象：{\"summary\":\"...\"}。严禁编造新金额，严禁使用保证成交/必卖/稳赚/包出等承诺词；若 passed=false，不得声称已通过或无需修改。";
            String user = json.writeValueAsString(Map.of(
                "skuLabel", facts.skuLabel(),
                "passed", outcome.passed(),
                "items", outcome.items()
            ));
            var body = request(system, user);
            body.set("response_format", json.createObjectNode().put("type", "json_object"));
            Duration auditTimeout = Duration.ofMillis(Math.min(6000L, model.timeout().toMillis()));
            var msg = message(model.complete(body, requestId, auditTimeout));
            if (msg.path("tool_calls").size() > 0) throw new ModelFailure("UNEXPECTED_TOOL_CALL");
            String summary = quoteValidator.validateAuditSummary(msg.path("content").asText(""), outcome.passed(), quote, requestId);
            trace(requestId, "audit", AUDIT_PROMPT, "AI_AUDIT", null, start);
            return new AuditResult(outcome.passed(), outcome.items(), summary,
                "AI_AUDIT", "AI 自检", null, requestId, model.model(), AUDIT_PROMPT, List.copyOf(traceSteps));
        } catch (ModelFailure failure) {
            trace(requestId, "audit", AUDIT_PROMPT, "RULES", failure.getMessage(), start);
            return new AuditResult(outcome.passed(), outcome.items(), outcome.summary(),
                "RULES", "合规自检", failure.getMessage(), requestId, model.model(), AUDIT_PROMPT, List.copyOf(traceSteps));
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            trace(requestId, "audit", AUDIT_PROMPT, "RULES", "AUDIT_SUMMARY_INVALID", start);
            return new AuditResult(outcome.passed(), outcome.items(), outcome.summary(),
                "RULES", "合规自检", "AUDIT_SUMMARY_INVALID", requestId, model.model(), AUDIT_PROMPT, List.copyOf(traceSteps));
        }
    }

    public QuoteCard quote(Selection selection, String requestId) {
        long start = System.nanoTime();
        long deadlineNanos = start + TimeUnit.MILLISECONDS.toNanos(quoteBudgetMs);
        var facts = trade.facts(selection, requestId);
        Quote quote = null;
        PriceFactors factors = null;
        MarketComp marketComp = null;
        var traceSteps = new ArrayList<ToolStep>();
        var calledTools = new LinkedHashSet<String>();
        try {
            String system = QUOTE_PROMPT + "\n你是二手数码行情诊断与定价分析助手。你有 3 个只读工具："
                + "get_mock_quote（必调，查近 90 天同款同成色成交行情分位数）、get_price_factors（查成色/瑕疵折价梯度）、get_active_market_comp（查平台同款在售商品）。"
                + "参数必须逐字使用给定的 match 条件，严禁修改任何字段或扩大匹配；建议首轮并行调用全部 3 个工具，最多 2 轮工具调用。"
                + "工具返回完成后，只输出 JSON：{\"explanation\":\"...\"}。"
                + "要求：explanation 为 1–2 句简洁自然的人话行情解读（20–200 字），如“近 90 天同款同成色成交参考中位价 ¥3,380（常见区间 ¥3,310～¥3,450），较近新无瑕基准低 ¥220；当前同款在售 2 件（最低 ¥3,299）。”；"
                + "严禁出现“模拟样本”“版本 2026.xx”等内部术语，严禁编造工具结果之外的金额，严禁出现“保证成交/必卖/稳赚/包出”等承诺词；"
                + "若近期成交记录不足 5 条，严禁输出任何建议价或货币数字，只需简洁说明记录较少并建议结合成色自主定价。";
            var body = request(system, "skuLabel=" + facts.skuLabel() + "\nmatch=" + json.writeValueAsString(facts.match()));
            var tools = json.createArrayNode()
                .add(tool(TOOL_MOCK_QUOTE, "只读查询严格匹配条件的近期成交行情统计（中位价、Q25、Q75、成交条数）；不访问真实订单，不修改商品或售价。", facts.match()))
                .add(tool(TOOL_PRICE_FACTORS, "只读查询同款 SKU 在不同成色和瑕疵档位下的行情中位价梯度及相对近新无瑕基准的差价。", facts.match()))
                .add(tool(TOOL_MARKET_COMP, "只读查询当前平台同款 SKU 在售商品件数及最低/中位/最高挂牌价，不含卖家隐私。", facts.match()));
            body.set("tools", tools);
            body.put("tool_choice", "auto");

            var messages = (ArrayNode) body.get("messages");
            JsonNode finalMessage = null;

            for (int round = 0; round <= MAX_TOOL_ROUNDS; round++) {
                boolean mustFinish = (round == MAX_TOOL_ROUNDS) || (calledTools.size() == ALLOWED_QUOTE_TOOLS.size());
                if (mustFinish) {
                    body.put("tool_choice", "none");
                    body.set("response_format", json.createObjectNode().put("type", "json_object"));
                    messages.addObject().put("role", "user").put("content", finalQuoteInstruction(quote));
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
                    if (round == 0) throw new ModelFailure("TOOL_CALL_REQUIRED_OR_BUDGET");
                    finalMessage = responseMsg;
                    break;
                }

                if (calls.size() > ALLOWED_QUOTE_TOOLS.size()) {
                    throw new ModelFailure("TOOL_BUDGET_EXCEEDED");
                }

                // Validate ALL tool calls before executing any of them.
                var validatedCalls = new ArrayList<ValidatedCall>();
                var roundNames = new HashSet<String>();
                for (var call : calls) {
                    String type = call.path("type").asText();
                    String callId = call.path("id").asText();
                    String toolName = call.path("function").path("name").asText();
                    if (!"function".equals(type) || !ALLOWED_QUOTE_TOOLS.contains(toolName)
                        || !callId.matches("[A-Za-z0-9_.:-]{1,128}")) {
                        throw new ModelFailure("TOOL_INVALID_CALL");
                    }
                    if (calledTools.contains(toolName) || !roundNames.add(toolName)) {
                        throw new ModelFailure("TOOL_BUDGET_EXCEEDED");
                    }
                    Match requested;
                    try {
                        requested = json.readValue(call.path("function").path("arguments").asText(), Match.class);
                    } catch (Exception invalid) {
                        throw new ModelFailure("TOOL_ARGUMENT_MISMATCH");
                    }
                    if (!facts.match().equals(requested)) {
                        throw new ModelFailure("TOOL_ARGUMENT_MISMATCH");
                    }
                    LOG.info("requestId={} event=tool_validated tool={} match={}", requestId, toolName, requested);
                    validatedCalls.add(new ValidatedCall(callId, toolName, requested));
                }

                // Append sanitized assistant tool_calls turn preserving exact original call IDs.
                var assistant = json.createObjectNode().put("role", "assistant");
                assistant.putNull("content");
                assistant.set("tool_calls", calls);
                messages.add(assistant);

                // Execute validated read-only tools against trade /internal/* HTTP APIs.
                for (var vc : validatedCalls) {
                    calledTools.add(vc.toolName());
                    long t0 = System.nanoTime();
                    Object toolResult;
                    String summary;
                    switch (vc.toolName()) {
                        case TOOL_MOCK_QUOTE -> {
                            quote = trade.quote(vc.match(), requestId);
                            toolResult = quote;
                            summary = summarizeQuote(quote);
                        }
                        case TOOL_PRICE_FACTORS -> {
                            factors = trade.priceFactors(vc.match(), requestId);
                            toolResult = factors;
                            summary = summarizeFactors(factors);
                        }
                        case TOOL_MARKET_COMP -> {
                            marketComp = trade.marketComp(vc.match(), requestId);
                            toolResult = marketComp;
                            summary = summarizeComp(marketComp);
                        }
                        default -> throw new ModelFailure("TOOL_INVALID_CALL");
                    }
                    traceSteps.add(new ToolStep(vc.toolName(), summary, "OK", elapsedMs(t0)));
                    messages.addObject()
                        .put("role", "tool")
                        .put("tool_call_id", vc.callId())
                        .put("content", json.writeValueAsString(toolResult));
                }
            }

            if (quote == null || finalMessage == null) {
                throw new ModelFailure("TOOL_CALL_REQUIRED_OR_BUDGET");
            }
            String validatedExplanation = quoteValidator.validateQuoteExplanation(
                finalMessage.path("content").asText(""), facts, quote, factors, marketComp, requestId);

            // Ensure QuoteCard always carries complete trade-authoritative factors and marketComp.
            if (factors == null) factors = fetchFactorsSafely(facts.match(), requestId, traceSteps);
            if (marketComp == null) marketComp = fetchCompSafely(facts.match(), requestId, traceSteps);

            var strategy = DraftRules.strategyOf(quote);
            trace(requestId, "quote", QUOTE_PROMPT, "AI_TOOL", null, start);
            return new QuoteCard(quote, validatedExplanation, "AI_TOOL", "近期行情 · AI 分析", null,
                requestId, model.model(), QUOTE_PROMPT, strategy, factors, marketComp, List.copyOf(traceSteps));
        } catch (ModelFailure failure) {
            return statistics(facts, quote, factors, marketComp, traceSteps, requestId, failure.getMessage(), start);
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            return statistics(facts, quote, factors, marketComp, traceSteps, requestId, "EXPLANATION_INVALID", start);
        }
    }

    private QuoteCard statistics(Facts facts, Quote quote, PriceFactors factors, MarketComp marketComp,
                                 List<ToolStep> traceSteps, String requestId, String reason, long start) {
        if (quote == null) {
            long t0 = System.nanoTime();
            quote = trade.quote(facts.match(), requestId);
            traceSteps.add(new ToolStep(TOOL_MOCK_QUOTE, summarizeQuote(quote), "OK", elapsedMs(t0)));
        }
        if (factors == null) factors = fetchFactorsSafely(facts.match(), requestId, traceSteps);
        if (marketComp == null) marketComp = fetchCompSafely(facts.match(), requestId, traceSteps);

        var strategy = DraftRules.strategyOf(quote);
        String explanation = DraftRules.deterministicQuoteExplanation(quote, factors, marketComp);
        trace(requestId, "quote", QUOTE_PROMPT, "STATISTICS", reason, start);
        return new QuoteCard(quote, explanation, "STATISTICS", "近期行情 · 统计", reason,
            requestId, model.model(), QUOTE_PROMPT, strategy, factors, marketComp, List.copyOf(traceSteps));
    }

    private PriceFactors fetchFactorsSafely(Match match, String requestId, List<ToolStep> traceSteps) {
        long t0 = System.nanoTime();
        try {
            var result = trade.priceFactors(match, requestId);
            traceSteps.add(new ToolStep(TOOL_PRICE_FACTORS, summarizeFactors(result), "OK", elapsedMs(t0)));
            return result;
        } catch (ApiException unavailable) {
            traceSteps.add(new ToolStep(TOOL_PRICE_FACTORS, "折价梯度暂时不可用，已降级忽略", "DEGRADED", elapsedMs(t0)));
            return null;
        }
    }

    private MarketComp fetchCompSafely(Match match, String requestId, List<ToolStep> traceSteps) {
        long t0 = System.nanoTime();
        try {
            var result = trade.marketComp(match, requestId);
            traceSteps.add(new ToolStep(TOOL_MARKET_COMP, summarizeComp(result), "OK", elapsedMs(t0)));
            return result;
        } catch (ApiException unavailable) {
            traceSteps.add(new ToolStep(TOOL_MARKET_COMP, "在售竞品暂时不可用，已降级忽略", "DEGRADED", elapsedMs(t0)));
            return null;
        }
    }

    private Duration remainingBudget(long deadlineNanos) {
        long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
        if (remainingMs <= 0) throw new ModelFailure("MODEL_TIMEOUT");
        return Duration.ofMillis(Math.min(remainingMs, model.timeout().toMillis()));
    }

    private String finalQuoteInstruction(Quote quote) {
        if (quote != null && (quote.count() < 5 || quote.medianFen() == null)) {
            return "工具已执行完毕，不再调用工具。当前同配置近期成交记录不足 5 条，严禁输出任何建议价或货币数字。"
                + "请仅输出 JSON 对象 {\"explanation\":\"...\"}（1–2 句，20–160 字），简洁说明近期成交记录较少并建议结合成色自主定价，不要出现“模拟样本”等字样。";
        }
        return "工具已执行完毕，不再调用工具。价格卡核心数字直接使用工具结果；你仅输出 JSON 对象 {\"explanation\":\"...\"}（1–2 句，20–200 字）。"
            + "用简洁自然的商业人话总结近 90 天成交中位价/常见区间、相对近新无瑕基准差价与同款在售情况；严禁出现“模拟样本”或工具结果之外的金额，严禁出现保证成交/必卖/稳赚/包出等承诺词。";
    }

    private static String summarizeQuote(Quote quote) {
        if (quote.medianFen() == null) {
            return "匹配近期成交 " + quote.count() + " 条（不足 5 条，暂不提供参考价）";
        }
        return "匹配近期成交 " + quote.count() + " 条，中位价 ¥" + DraftRules.formatYuan(quote.medianFen())
            + "（区间 ¥" + DraftRules.formatYuan(quote.q25Fen()) + "～¥" + DraftRules.formatYuan(quote.q75Fen()) + "）";
    }

    private static String summarizeFactors(PriceFactors factors) {
        if (factors.baselineMedianFen() == null) {
            return "基准档样本不足 5 条，已返回成色与瑕疵梯度";
        }
        return "近新无瑕基准 ¥" + DraftRules.roundYuan(factors.baselineMedianFen())
            + "，成色 " + factors.conditionLadder().size() + " 档 / 瑕疵 " + factors.defectLadder().size() + " 档";
    }

    private static String summarizeComp(MarketComp comp) {
        if (comp.activeCount() == 0) return "平台当前暂无同款在售商品";
        return "平台同款在售 " + comp.activeCount() + " 件，最低 ¥" + DraftRules.roundYuan(comp.minPriceFen());
    }

    private static long elapsedMs(long startNano) {
        return Math.max(0L, (System.nanoTime() - startNano) / 1_000_000L);
    }

    private ObjectNode request(String system, String user) {
        var body = json.createObjectNode();
        body.put("max_tokens", 2048);
        var messages = body.putArray("messages");
        messages.addObject().put("role", "system").put("content", system);
        messages.addObject().put("role", "user").put("content", user);
        return body;
    }

    private ObjectNode tool(String name, String description, Match match) {
        var tool = json.createObjectNode().put("type", "function");
        var function = tool.putObject("function");
        function.put("name", name).put("description", description);
        var parameters = function.putObject("parameters").put("type", "object").put("additionalProperties", false);
        var properties = parameters.putObject("properties");
        var required = parameters.putArray("required");
        json.valueToTree(match).fields().forEachRemaining(e -> {
            properties.putObject(e.getKey()).put("type", "string").putArray("enum").add(e.getValue().asText());
            required.add(e.getKey());
        });
        return tool;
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

    private void trace(String id, String operation, String version, String source, String reason, long start) {
        LOG.info("requestId={} event=ai_result operation={} model={} promptVersion={} source={} reason={} elapsedMs={}",
            id, operation, model.model(), version, source, reason, (System.nanoTime() - start) / 1_000_000);
    }

    private record ValidatedCall(String callId, String toolName, Match match) {}
}
