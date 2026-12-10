package cn.edu.idle.trade.quote;

import cn.edu.idle.common.*;
import cn.edu.idle.common.AiContracts.*;
import cn.edu.idle.trade.catalog.*;
import cn.edu.idle.trade.market.MarketService;
import java.util.*;
import org.slf4j.*;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
public class QuoteController {
    private static final Logger LOG = LoggerFactory.getLogger(QuoteController.class);
    private final CatalogService catalog;
    private final FactsService facts;
    private final QuoteService quotes;
    private final MarketService market;
    public QuoteController(CatalogService catalog, FactsService facts, QuoteService quotes, MarketService market) {
        this.catalog = catalog; this.facts = facts; this.quotes = quotes; this.market = market;
    }
    @PostMapping("/internal/facts")
    public ResponseEntity<?> facts(@RequestBody SelectionRequest request) {
        var validation = catalog.validate(request);
        return validation.valid() ? ResponseEntity.ok(facts.resolve(request)) : ResponseEntity.unprocessableEntity().body(validation);
    }
    @PostMapping("/internal/quotes")
    public Quote internalQuote(@RequestBody Match match) { return quotes.quote(match); }

    @PostMapping("/internal/quotes/factors")
    public PriceFactors internalFactors(@RequestBody Match match) { return quotes.factors(match); }

    @PostMapping("/internal/market/comp")
    public MarketComp internalMarketComp(@RequestBody Match match) { return quotes.marketComp(match); }

    @GetMapping("/internal/catalog/summary")
    public CatalogBrief internalCatalogSummary() { return catalog.summary(); }

    @PostMapping("/internal/market/search")
    public List<MarketCandidate> internalMarketSearch(@RequestBody(required = false) MarketSearchRequest request) {
        return market.searchCandidates(request);
    }

    // Authenticated fallbacks also work while the entire ai process is stopped.
    @PostMapping("/api/trade/drafts/template")
    public ResponseEntity<?> template(@RequestBody DraftRequest request) {
        String style = DraftRules.normalizeStyle(request.style());
        var selection = new SelectionRequest(request.category(), request.catalogVersion(), request.skuId(), request.selections());
        var validation = catalog.validate(selection);
        if (!validation.valid()) return ResponseEntity.unprocessableEntity().body(validation);
        var resolved = facts.resolve(selection);
        var text = DraftRules.styledTemplate(resolved, style);
        var auditHints = DraftRules.audit(resolved, null, text.title(), text.description(), null, false).items();
        return ResponseEntity.ok(new Draft(text.title(), text.description(), "TEMPLATE", "智能草稿", "AI_UNAVAILABLE",
            RequestTraceFilter.requestId(), null, "options-template-v1", style, auditHints));
    }

    @PostMapping("/api/trade/drafts/audit")
    public ResponseEntity<?> audit(@RequestBody AuditRequest request) {
        if (request.priceFen() != null && (request.priceFen() <= 0 || request.priceFen() > 100_000_000L)) {
            throw new ApiException(400, "INVALID_PRICE", "售价必须为合法的正整数分");
        }
        var selection = new SelectionRequest(request.category(), request.catalogVersion(), request.skuId(), request.selections());
        var validation = catalog.validate(selection);
        if (!validation.valid()) return ResponseEntity.unprocessableEntity().body(validation);
        var trace = new ArrayList<ToolStep>();
        long t0 = System.nanoTime();
        var resolved = facts.resolve(selection);
        trace.add(new ToolStep("get_facts", "已校验商品配置与状态事实（" + resolved.skuLabel() + "）", "OK", elapsedMs(t0)));

        long t1 = System.nanoTime();
        var quote = quotes.quote(resolved.match());
        String quoteSummary = quote.medianFen() == null
            ? "匹配近期成交 " + quote.count() + " 条（不足 5 条）"
            : "匹配近期成交 " + quote.count() + " 条，中位价 ¥" + DraftRules.formatYuan(quote.medianFen());
        trace.add(new ToolStep("get_mock_quote", quoteSummary, "OK", elapsedMs(t1)));

        var outcome = DraftRules.audit(resolved, quote, request.title(), request.description(), request.priceFen(), true);
        return ResponseEntity.ok(new AuditResult(outcome.passed(), outcome.items(), outcome.summary(),
            "RULES", "合规自检", "AI_UNAVAILABLE",
            RequestTraceFilter.requestId(), null, "draft-audit-rules-v1", List.copyOf(trace)));
    }

    @PostMapping("/api/trade/quotes")
    public ResponseEntity<?> fallbackQuote(@RequestBody SelectionRequest request) {
        var validation = catalog.validate(request);
        if (!validation.valid()) return ResponseEntity.unprocessableEntity().body(validation);
        var match = facts.resolve(request).match();
        var trace = new ArrayList<ToolStep>();

        long t0 = System.nanoTime();
        var quote = quotes.quote(match);
        String quoteSummary = quote.medianFen() == null
            ? "匹配近期成交 " + quote.count() + " 条（不足 5 条）"
            : "匹配近期成交 " + quote.count() + " 条，中位价 ¥" + DraftRules.formatYuan(quote.medianFen())
                + "（区间 ¥" + DraftRules.formatYuan(quote.q25Fen()) + "～¥" + DraftRules.formatYuan(quote.q75Fen()) + "）";
        trace.add(new ToolStep("get_mock_quote", quoteSummary, "OK", elapsedMs(t0)));

        long t1 = System.nanoTime();
        var factors = quotes.factors(match);
        String factorSummary = factors.baselineMedianFen() == null
            ? "基准档样本不足 5 条，已返回成色与瑕疵梯度"
            : "近新无瑕基准 ¥" + DraftRules.roundYuan(factors.baselineMedianFen())
                + "，成色梯度 " + factors.conditionLadder().size() + " 档 / 瑕疵梯度 " + factors.defectLadder().size() + " 档";
        trace.add(new ToolStep("get_price_factors", factorSummary, "OK", elapsedMs(t1)));

        long t2 = System.nanoTime();
        MarketComp marketComp;
        try {
            marketComp = quotes.marketComp(match);
            String compSummary = marketComp.activeCount() > 0
                ? "平台同款在售 " + marketComp.activeCount() + " 件，最低 ¥" + DraftRules.roundYuan(marketComp.minPriceFen())
                : "平台当前暂无同款在售商品";
            trace.add(new ToolStep("get_active_market_comp", compSummary, "OK", elapsedMs(t2)));
        } catch (DataAccessException degraded) {
            LOG.warn("requestId={} event=market_comp_degraded skuId={} errorType={}",
                RequestTraceFilter.requestId(), match.skuId(), degraded.getClass().getSimpleName());
            marketComp = new MarketComp(match.category(), match.skuId(), 0, null, null, null);
            trace.add(new ToolStep("get_active_market_comp", "在售竞品查询暂不可用，已降级忽略", "DEGRADED", elapsedMs(t2)));
        }

        var strategy = DraftRules.strategyOf(quote);
        String explanation = DraftRules.deterministicQuoteExplanation(quote, factors, marketComp);
        return ResponseEntity.ok(new QuoteCard(quote, explanation, "STATISTICS", "近期行情 · 统计",
            "AI_UNAVAILABLE", RequestTraceFilter.requestId(), null, "quote-statistics-v1",
            strategy, factors, marketComp, List.copyOf(trace)));
    }

    private static long elapsedMs(long startNano) {
        return Math.max(0L, (System.nanoTime() - startNano) / 1_000_000L);
    }
}
