package cn.edu.idle.ai;

import cn.edu.idle.common.*;
import cn.edu.idle.common.AiContracts.*;
import com.fasterxml.jackson.databind.*;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class TradeClient {
    private static final Logger LOG=LoggerFactory.getLogger(TradeClient.class);
    private final ObjectMapper json;
    private final String baseUrl, internalToken;
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).followRedirects(HttpClient.Redirect.NEVER).build();
    public TradeClient(ObjectMapper json, @Value("${trade.base-url:http://127.0.0.1:18082}") String baseUrl,
                       @Value("${auth.internal-token:}") String internalToken) {
        this.json=json; this.baseUrl=baseUrl.replaceAll("/+$", ""); this.internalToken=internalToken;
    }
    public Facts facts(Selection selection, String requestId) {
        var result=post("/internal/facts", selection, Facts.class, requestId);
        if (result.match()==null || result.facts()==null || result.template()==null || result.skuLabel()==null
            || !java.util.Objects.equals(result.category(), selection.category()) || !java.util.Objects.equals(result.skuId(), selection.skuId())
            || !java.util.Objects.equals(result.catalogVersion(), selection.catalogVersion())
            || !selectionsMatch(selection.selections(), result.selections())) throw unavailable();
        LOG.info("requestId={} event=facts_resolved category={} skuId={} condition={} defectGroup={}", requestId, result.category(), result.skuId(), result.match().condition(), result.match().defectGroup());
        return result;
    }
    private static boolean selectionsMatch(Map<String, List<String>> requested, Map<String, List<String>> returned) {
        if (requested==null || returned==null || !returned.keySet().containsAll(requested.keySet())) return false;
        for (var entry:returned.entrySet()) {
            var returnedValues=entry.getValue();
            if (returnedValues==null) return false;
            var requestedValues=requested.get(entry.getKey());
            if (requestedValues==null) {
                if (!returnedValues.isEmpty()) return false;
            } else if (!new HashSet<>(returnedValues).equals(new HashSet<>(requestedValues))) {
                return false;
            }
        }
        return true;
    }
    public Quote quote(Match match, String requestId) {
        var q=post("/internal/quotes", match, Quote.class, requestId);
        if (!"SIMULATED".equals(q.source()) || !match.equals(q.match()) || q.count()<0 || q.asOf()==null || q.sampleVersion()==null
            || (q.count()<5 ? q.medianFen()!=null || q.q25Fen()!=null || q.q75Fen()!=null
                : q.medianFen()==null || q.q25Fen()==null || q.q75Fen()==null || q.q25Fen()<1 || q.q25Fen()>q.medianFen() || q.medianFen()>q.q75Fen() || q.q75Fen()>100_000_000L)) throw unavailable();
        LOG.info("requestId={} event=quote_result match={} count={} medianFen={} q25Fen={} q75Fen={} asOf={} sampleVersion={} source={}",
            requestId, match, q.count(), q.medianFen(), q.q25Fen(), q.q75Fen(), q.asOf(), q.sampleVersion(), q.source());
        return q;
    }
    public PriceFactors priceFactors(Match match, String requestId) {
        var f=post("/internal/quotes/factors", match, PriceFactors.class, requestId);
        if (f.baseline()==null || f.conditionLadder()==null || f.defectLadder()==null
            || !java.util.Objects.equals(match.category(), f.baseline().category())
            || !java.util.Objects.equals(match.skuId(), f.baseline().skuId())
            || !validPrice(f.baselineMedianFen())
            || f.conditionLadder().stream().anyMatch(p -> p==null || p.count()<0 || !validPrice(p.medianFen()))
            || f.defectLadder().stream().anyMatch(p -> p==null || p.count()<0 || !validPrice(p.medianFen()))) {
            throw unavailable();
        }
        LOG.info("requestId={} event=price_factors_result match={} baselineMedianFen={} conditionCount={} defectCount={}",
            requestId, match, f.baselineMedianFen(), f.conditionLadder().size(), f.defectLadder().size());
        return f;
    }
    public MarketComp marketComp(Match match, String requestId) {
        var c=post("/internal/market/comp", match, MarketComp.class, requestId);
        if (!java.util.Objects.equals(match.category(), c.category())
            || !java.util.Objects.equals(match.skuId(), c.skuId())
            || c.activeCount()<0
            || (c.activeCount()==0
                ? c.minPriceFen()!=null || c.medianPriceFen()!=null || c.maxPriceFen()!=null
                : c.minPriceFen()==null || c.medianPriceFen()==null || c.maxPriceFen()==null
                    || c.minPriceFen()<1 || c.minPriceFen()>c.medianPriceFen()
                    || c.medianPriceFen()>c.maxPriceFen() || c.maxPriceFen()>100_000_000L)) {
            throw unavailable();
        }
        LOG.info("requestId={} event=market_comp_result skuId={} activeCount={} minPriceFen={} medianPriceFen={} maxPriceFen={}",
            requestId, match.skuId(), c.activeCount(), c.minPriceFen(), c.medianPriceFen(), c.maxPriceFen());
        return c;
    }
    public CatalogBrief catalogSummary(String requestId) {
        var brief = get("/internal/catalog/summary", CatalogBrief.class, requestId);
        if (brief.version() == null || brief.version().isBlank()
            || brief.categories() == null || brief.categories().isEmpty()
            || brief.categories().stream().anyMatch(c -> c == null || c.id() == null || c.id().isBlank() || c.skuCount() < 0)) {
            throw unavailable();
        }
        LOG.info("requestId={} event=catalog_summary_result version={} categoryCount={}",
            requestId, brief.version(), brief.categories().size());
        return brief;
    }
    public List<MarketCandidate> searchMarket(MarketSearchRequest request, String requestId) {
        var payload = request == null ? new MarketSearchRequest(null, null, null, 10) : request;
        var arr = post("/internal/market/search", payload, MarketCandidate[].class, requestId);
        for (var item : arr) {
            if (item == null || item.listingId() == null || item.listingId().isBlank()
                || item.category() == null || item.category().isBlank()
                || item.skuId() == null || item.skuId().isBlank()
                || item.title() == null || item.title().isBlank()
                || item.priceFen() < 1 || item.priceFen() > 100_000_000L) {
                throw unavailable();
            }
        }
        LOG.info("requestId={} event=market_search_result category={} maxPriceFen={} count={}",
            requestId, payload.category(), payload.maxPriceFen(), arr.length);
        return List.of(arr);
    }
    private static boolean validPrice(Long priceFen) {
        return priceFen==null || (priceFen>=1 && priceFen<=100_000_000L);
    }
    private <T> T get(String path, Class<T> type, String requestId) {
        if (internalToken.length()<32) throw unavailable();
        String traceId = (requestId == null || requestId.isBlank()) ? UUID.randomUUID().toString() : requestId;
        try {
            var request=HttpRequest.newBuilder(URI.create(baseUrl+path)).timeout(Duration.ofSeconds(3))
                .header("X-Internal-Token", internalToken).header("X-Request-Id", traceId)
                .GET().build();
            var response=BoundedHttp.send(http,request,Duration.ofSeconds(3));
            if (response.statusCode()!=200 || response.body().length()>131072) throw unavailable();
            var result=json.readValue(response.body(),type);
            if (result==null) throw unavailable();
            return result;
        } catch (ApiException expected) { throw expected;
        } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw unavailable();
        } catch (Exception invalid) { throw unavailable(); }
    }
    private <T> T post(String path, Object body, Class<T> type, String requestId) {
        if (internalToken.length()<32) throw unavailable();
        String traceId = (requestId == null || requestId.isBlank()) ? UUID.randomUUID().toString() : requestId;
        try {
            var request=HttpRequest.newBuilder(URI.create(baseUrl+path)).timeout(Duration.ofSeconds(3))
                .header("Content-Type", "application/json").header("X-Internal-Token", internalToken).header("X-Request-Id", traceId)
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body),StandardCharsets.UTF_8)).build();
            var response=BoundedHttp.send(http,request,Duration.ofSeconds(3));
            if (response.statusCode()==422) throw new SelectionRejected(json.readTree(response.body()));
            if (response.statusCode()!=200 || response.body().length()>131072) throw unavailable();
            var result=json.readValue(response.body(),type);
            if (result==null) throw unavailable();
            return result;
        } catch (SelectionRejected | ApiException expected) { throw expected;
        } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw unavailable();
        } catch (Exception invalid) { throw unavailable(); }
    }
    private ApiException unavailable() { return new ApiException(503,"TRADE_UNAVAILABLE","商品事实或模拟统计暂时不可用，请保留选项并手动填写"); }
}
