package cn.edu.idle.trade.quote;

import cn.edu.idle.common.AiContracts.*;
import cn.edu.idle.common.RequestTraceFilter;
import cn.edu.idle.trade.market.MarketRepository;
import java.util.*;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class QuoteService {
    private static final Logger LOG = LoggerFactory.getLogger(QuoteService.class);
    private static final List<Map.Entry<String, String>> DEFECT_GROUPS = List.of(
        Map.entry("NONE", "无明显瑕疵"),
        Map.entry("COSMETIC", "外观瑕疵"),
        Map.entry("STRUCTURAL", "结构磕碰"),
        Map.entry("FUNCTIONAL", "功能异常")
    );
    private final MockPriceStore store;
    private final FactsService facts;
    private final MarketRepository marketRepository;

    QuoteService(MockPriceStore store, FactsService facts) {
        this(store, facts, null);
    }

    @Autowired
    public QuoteService(MockPriceStore store, FactsService facts, MarketRepository marketRepository) {
        this.store = store;
        this.facts = facts;
        this.marketRepository = marketRepository;
    }

    public Quote quote(Match match) {
        facts.validateMatch(match);
        var result = computeQuote(match);
        LOG.info("requestId={} event=mock_quote match={} count={} medianFen={} q25Fen={} q75Fen={} asOf={} sampleVersion={} source={}",
            RequestTraceFilter.requestId(), match, result.count(), result.medianFen(), result.q25Fen(), result.q75Fen(), result.asOf(), result.sampleVersion(), result.source());
        return result;
    }

    public PriceFactors factors(Match match) {
        facts.validateMatch(match);
        var baseline = new Match(match.catalogVersion(), match.category(), match.skuId(),
            match.category() + ".condition.like_new", "NONE");
        var baselineQuote = computeQuote(baseline);
        var currentQuote = computeQuote(match);
        Long currentMedian = currentQuote.medianFen();

        var conditionLadder = new ArrayList<PriceFactorPoint>();
        for (var opt : facts.conditionOptions(match.category())) {
            var q = computeQuote(new Match(match.catalogVersion(), match.category(), match.skuId(), opt.id(), match.defectGroup()));
            Long delta = (q.medianFen() != null && currentMedian != null) ? q.medianFen() - currentMedian : null;
            conditionLadder.add(new PriceFactorPoint("condition", opt.id(), opt.label(), q.medianFen(), q.count(), delta));
        }

        var noneQuote = computeQuote(new Match(match.catalogVersion(), match.category(), match.skuId(), match.condition(), "NONE"));
        Long noneMedian = noneQuote.medianFen();
        var defectLadder = new ArrayList<PriceFactorPoint>();
        for (var entry : DEFECT_GROUPS) {
            var q = computeQuote(new Match(match.catalogVersion(), match.category(), match.skuId(), match.condition(), entry.getKey()));
            Long delta = (q.medianFen() != null && noneMedian != null) ? q.medianFen() - noneMedian : null;
            defectLadder.add(new PriceFactorPoint("defectGroup", entry.getKey(), entry.getValue(), q.medianFen(), q.count(), delta));
        }

        var result = new PriceFactors(baseline, baselineQuote.medianFen(), List.copyOf(conditionLadder), List.copyOf(defectLadder));
        LOG.info("requestId={} event=price_factors match={} baselineMedianFen={} conditionCount={} defectCount={}",
            RequestTraceFilter.requestId(), match, result.baselineMedianFen(), conditionLadder.size(), defectLadder.size());
        return result;
    }

    public MarketComp marketComp(Match match) {
        facts.validateMatch(match);
        List<Long> prices = marketRepository == null ? List.of() : marketRepository.activePricesBySku(match.skuId());
        MarketComp result = prices.isEmpty()
            ? new MarketComp(match.category(), match.skuId(), 0, null, null, null)
            : new MarketComp(match.category(), match.skuId(), prices.size(),
                prices.getFirst(), percentile(prices, 50), prices.getLast());
        LOG.info("requestId={} event=market_comp skuId={} activeCount={} minPriceFen={} medianPriceFen={} maxPriceFen={}",
            RequestTraceFilter.requestId(), match.skuId(), result.activeCount(),
            result.minPriceFen(), result.medianPriceFen(), result.maxPriceFen());
        return result;
    }

    private Quote computeQuote(Match match) {
        var meta = store.metadata();
        var prices = store.samples().stream()
            .filter(s -> s.version().equals(meta.sampleVersion()) && s.category().equals(match.category())
                && s.sku().equals(match.skuId()) && s.condition().equals(match.condition()) && s.defectGroup().equals(match.defectGroup()))
            .filter(s -> !s.date().isAfter(meta.asOf()) && !s.date().isBefore(meta.asOf().minusDays(89)))
            .filter(s -> s.priceFen() != null && s.priceFen() > 0 && s.priceFen() <= 100_000_000L)
            .map(MockPriceStore.Sample::priceFen).sorted().toList();
        boolean enough = prices.size() >= 5;
        return new Quote(prices.size(), enough ? percentile(prices, 50) : null, enough ? percentile(prices, 25) : null,
            enough ? percentile(prices, 75) : null, meta.asOf().toString(), meta.sampleVersion(), MockPriceStore.SOURCE, match);
    }

    // Integer arithmetic in Fen; fractional Fen at the final interpolation are rounded HALF_UP.
    static long percentile(List<Long> sorted, int percent) {
        int scaled = (sorted.size() - 1) * percent, low = scaled / 100, remainder = scaled % 100;
        long a = sorted.get(low), b = sorted.get(Math.min(low + 1, sorted.size() - 1));
        return (a * (100 - remainder) + b * remainder + 50) / 100;
    }
}
