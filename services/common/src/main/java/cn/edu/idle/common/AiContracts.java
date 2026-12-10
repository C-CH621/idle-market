package cn.edu.idle.common;

import java.util.List;
import java.util.Map;

/** HTTP contracts only; each service still owns its data and business rules. */
public final class AiContracts {
    private AiContracts() {}
    public record Selection(String category, String catalogVersion, String skuId, Map<String, List<String>> selections) {}
    public record Choice(String id, String label) {}
    public record Fact(String fieldId, String label, String kind, List<Choice> options) {}
    public record Match(String catalogVersion, String category, String skuId, String condition, String defectGroup) {}
    public record DraftText(String title, String description) {}
    public record Facts(String category, String catalogVersion, String skuId, String skuLabel,
                        Map<String, List<String>> selections, List<Fact> facts, Match match, DraftText template) {}
    public record Quote(int count, Long medianFen, Long q25Fen, Long q75Fen, String asOf,
                        String sampleVersion, String source, Match match) {}

    public record ToolStep(String tool, String summary, String status, long elapsedMs) {}
    public record DraftRequest(String category, String catalogVersion, String skuId,
                               Map<String, List<String>> selections, String style) {}
    public record AuditItem(String level, String field, String message) {}
    public record AuditRequest(String category, String catalogVersion, String skuId,
                               Map<String, List<String>> selections, String title, String description, Long priceFen) {}
    public record AuditResult(boolean passed, List<AuditItem> items, String summary, String generationSource,
                              String label, String reason, String requestId, String model, String promptVersion,
                              List<ToolStep> trace) {}
    public record PriceFactorPoint(String dimension, String key, String label, Long medianFen, int count, Long deltaFen) {}
    public record PriceFactors(Match baseline, Long baselineMedianFen,
                               List<PriceFactorPoint> conditionLadder, List<PriceFactorPoint> defectLadder) {}
    public record MarketComp(String category, String skuId, int activeCount,
                             Long minPriceFen, Long medianPriceFen, Long maxPriceFen) {}
    public record PriceStrategy(Long quickSellFen, Long balancedFen, Long patientFen) {}

    public record Draft(String title, String description, String generationSource, String label,
                        String reason, String requestId, String model, String promptVersion,
                        String style, List<AuditItem> auditHints) {
        public Draft(String title, String description, String generationSource, String label,
                     String reason, String requestId, String model, String promptVersion) {
            this(title, description, generationSource, label, reason, requestId, model, promptVersion, "objective", List.of());
        }
    }

    public record QuoteCard(Quote quote, String explanation, String generationSource, String label,
                            String reason, String requestId, String model, String promptVersion,
                            PriceStrategy strategy, PriceFactors factors, MarketComp marketComp, List<ToolStep> trace) {
        public QuoteCard(Quote quote, String explanation, String generationSource, String label,
                         String reason, String requestId, String model, String promptVersion) {
            this(quote, explanation, generationSource, label, reason, requestId, model, promptVersion, null, null, null, List.of());
        }
    }

    public record AdvisorTurn(String role, String content) {}
    public record AdvisorRequest(String query, List<AdvisorTurn> history, String preferredCategory, Long maxBudgetFen) {}
    public record MarketCandidate(String listingId, String category, String skuId, String skuLabel, String title,
                                  long priceFen, String conditionId, String conditionLabel, String defectGroup,
                                  List<String> defectLabels, List<String> accessoryLabels, List<String> unknownLabels,
                                  String createdAt) {}
    public record MarketSearchRequest(String category, String keyword, Long maxPriceFen, Integer limit) {}
    public record CategoryBrief(String id, String label, List<String> brands, int skuCount) {}
    public record CatalogBrief(String version, List<CategoryBrief> categories) {}
    public record AdvisorRecommendation(String listingId, String category, String title, long priceFen,
                                        Long medianFen, Long q25Fen, Long q75Fen, Integer sampleCount,
                                        String valueVerdict, String valueBadge, String reason,
                                        List<String> riskAlerts, List<String> inspectionChecklist) {}
    public record AdvisorResponse(String reply, List<AdvisorRecommendation> recommendations,
                                  List<String> followUpQuestions, String generationSource, String label,
                                  String reason, String requestId, String model, String promptVersion,
                                  List<ToolStep> trace) {}
}
