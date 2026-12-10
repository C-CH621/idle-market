package cn.edu.idle.ai;

import cn.edu.idle.common.AiContracts.*;
import cn.edu.idle.common.DraftRules;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import java.util.regex.*;
import org.slf4j.*;

/**
 * Grounded numeric and anti-promise validator for quote analyst explanations and optional AI audit summaries.
 */
final class QuoteExplanationValidator {
    private static final Logger LOG = LoggerFactory.getLogger(QuoteExplanationValidator.class);

    private static final List<String> FORBIDDEN_PROMISES = List.of(
        "保证成交", "必卖", "稳赚", "包出", "必定成交", "保卖", "稳出",
        "保证卖出", "绝对能卖", "肯定能卖", "包成交", "保底成交", "稳赢", "秒出保证"
    );
    private static final Pattern PROMISE_PATTERN = Pattern.compile("保证.{0,6}(成交|卖出|售出|出掉)");
    private static final List<String> SUFFICIENT_CONTEXT_CUES = List.of(
        "行情", "参考", "中位", "区间", "成交", "定价", "挂牌", "均价", "基准", "折价"
    );
    private static final List<String> INSUFFICIENT_CONTEXT_CUES = List.of(
        "不足", "较少", "暂无", "自主", "自行", "参考", "行情"
    );
    private static final Pattern SENTENCE_SPLIT = Pattern.compile("[。！？!?]+");

    private static final Pattern MULT_MONEY_PATTERN = Pattern.compile("([0-9]+(?:\\.[0-9]+)?)\\s*([万千])(?:元|块)?");
    private static final Pattern CURRENCY_PREFIX_PATTERN = Pattern.compile("(?:¥|￥|RMB|人民币)\\s*([0-9][0-9,]*(?:\\.[0-9]+)?)");
    private static final Pattern CURRENCY_SUFFIX_PATTERN = Pattern.compile("([0-9][0-9,]*(?:\\.[0-9]+)?)\\s*(?:元|块|人民币)");
    private static final Pattern PRICE_KEYWORD_PATTERN = Pattern.compile(
        "(?:建议价|参考价|中位价|急出价?|稳妥价?|慢出价?|定价|报价|挂牌价|最低价?|最高价?|均价|基准价?|折价|差价|起拍价?|卖价|售价)\\s*[约为是：:]?\\s*(?:¥|￥)?\\s*([0-9][0-9,]*(?:\\.[0-9]+)?)");
    private static final Pattern PERCENT_PATTERN = Pattern.compile("([0-9]+(?:\\.[0-9]+)?)\\s*%");
    private static final Pattern STANDALONE_NUMBER_PATTERN = Pattern.compile("(?<![A-Za-z0-9.])([0-9][0-9,]*(?:\\.[0-9]+)?)(?![A-Za-z0-9.%])");
    private static final Pattern INTEGER_TOKEN_PATTERN = Pattern.compile("[0-9]+");

    private final ObjectMapper json;

    QuoteExplanationValidator(ObjectMapper json) {
        this.json = json.copy()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    String validateQuoteExplanation(String content, Facts facts, Quote quote, PriceFactors factors, MarketComp marketComp, String requestId) {
        try {
            var root = json.readTree(content);
            if (root == null || !root.isObject() || root.size() != 1 || !root.path("explanation").isTextual()) {
                LOG.info("requestId={} event=explanation_rejected reason=STRUCTURE", requestId);
                throw new ModelFailure("EXPLANATION_INVALID");
            }
            String text = root.path("explanation").asText().strip();
            if (text.length() < 18 || text.length() > 220) {
                LOG.info("requestId={} event=explanation_rejected reason=LENGTH len={}", requestId, text.length());
                throw new ModelFailure("EXPLANATION_INVALID");
            }
            long sentences = Arrays.stream(SENTENCE_SPLIT.split(text))
                .map(String::strip)
                .filter(s -> !s.isEmpty())
                .count();
            if (sentences < 1 || sentences > 3) {
                LOG.info("requestId={} event=explanation_rejected reason=SENTENCE_COUNT count={}", requestId, sentences);
                throw new ModelFailure("EXPLANATION_INVALID");
            }
            boolean insufficient = quote.count() < 5 || quote.medianFen() == null;
            List<String> requiredCues = insufficient ? INSUFFICIENT_CONTEXT_CUES : SUFFICIENT_CONTEXT_CUES;
            if (requiredCues.stream().noneMatch(text::contains)) {
                LOG.info("requestId={} event=explanation_rejected reason=MISSING_CONTEXT", requestId);
                throw new ModelFailure("EXPLANATION_INVALID");
            }
            if (hasForbiddenPromise(text)) {
                LOG.info("requestId={} event=explanation_rejected reason=PROMISE", requestId);
                throw new ModelFailure("EXPLANATION_INVALID");
            }

            if (insufficient) {
                if (!validateInsufficientNumbers(text, facts, quote, marketComp)) {
                    LOG.info("requestId={} event=explanation_rejected reason=INSUFFICIENT_SAMPLE_PRICE", requestId);
                    throw new ModelFailure("EXPLANATION_INVALID");
                }
            } else {
                if (!validateGroundedNumbers(text, facts, quote, factors, marketComp)) {
                    LOG.info("requestId={} event=explanation_rejected reason=UNGROUNDED_NUMBER", requestId);
                    throw new ModelFailure("EXPLANATION_INVALID");
                }
            }
            return text;
        } catch (ModelFailure expected) {
            throw expected;
        } catch (Exception invalid) {
            LOG.info("requestId={} event=explanation_rejected reason=JSON_PARSE", requestId);
            throw new ModelFailure("EXPLANATION_INVALID");
        }
    }

    String validateAuditSummary(String content, boolean passed, Quote quote, String requestId) {
        try {
            var root = json.readTree(content);
            if (root == null || !root.isObject() || root.size() != 1 || !root.path("summary").isTextual()) {
                throw new ModelFailure("AUDIT_SUMMARY_INVALID");
            }
            String text = root.path("summary").asText().strip();
            if (text.length() < 12 || text.length() > 160 || hasForbiddenPromise(text)) {
                throw new ModelFailure("AUDIT_SUMMARY_INVALID");
            }
            if (!passed && (text.contains("全部通过") || text.contains("已通过自检") || text.contains("无需修改") || text.contains("完全合规"))) {
                throw new ModelFailure("AUDIT_SUMMARY_INVALID");
            }
            // Prevent inventing arbitrary currency amounts in audit summary.
            var allowedFen = new HashSet<Long>();
            var allowedYuan = new HashSet<Long>();
            if (quote != null && quote.medianFen() != null) {
                addMoney(allowedFen, allowedYuan, quote.medianFen());
                addMoney(allowedFen, allowedYuan, quote.q25Fen());
                addMoney(allowedFen, allowedYuan, quote.q75Fen());
            }
            for (var pattern : List.of(CURRENCY_PREFIX_PATTERN, CURRENCY_SUFFIX_PATTERN)) {
                var m = pattern.matcher(text);
                while (m.find()) {
                    if (!isAllowedMoney(m.group(1), allowedFen, allowedYuan)) {
                        throw new ModelFailure("AUDIT_SUMMARY_INVALID");
                    }
                }
            }
            return text;
        } catch (ModelFailure expected) {
            throw expected;
        } catch (Exception invalid) {
            LOG.info("requestId={} event=audit_summary_rejected reason=JSON_PARSE", requestId);
            throw new ModelFailure("AUDIT_SUMMARY_INVALID");
        }
    }

    private static boolean hasForbiddenPromise(String text) {
        for (String phrase : FORBIDDEN_PROMISES) {
            if (text.contains(phrase)) return true;
        }
        return PROMISE_PATTERN.matcher(text).find();
    }

    private static boolean validateInsufficientNumbers(String text, Facts facts, Quote quote, MarketComp marketComp) {
        if (CURRENCY_PREFIX_PATTERN.matcher(text).find()
            || CURRENCY_SUFFIX_PATTERN.matcher(text).find()
            || PRICE_KEYWORD_PATTERN.matcher(text).find()
            || MULT_MONEY_PATTERN.matcher(text).find()) {
            return false;
        }
        var allowedMeta = collectMetaNumbers(facts, quote, null, marketComp);
        String scrubbed = text;
        if (quote.sampleVersion() != null && !quote.sampleVersion().isEmpty()) {
            scrubbed = scrubbed.replace(quote.sampleVersion(), " ");
        }
        if (quote.asOf() != null && !quote.asOf().isEmpty()) {
            scrubbed = scrubbed.replace(quote.asOf(), " ");
        }
        var m = STANDALONE_NUMBER_PATTERN.matcher(scrubbed);
        while (m.find()) {
            String raw = m.group(1).replace(",", "");
            if (raw.contains(".")) return false;
            try {
                long value = Long.parseLong(raw);
                if (!allowedMeta.contains(value)) return false;
            } catch (NumberFormatException e) {
                return false;
            }
        }
        return true;
    }

    private static boolean validateGroundedNumbers(String text, Facts facts, Quote quote, PriceFactors factors, MarketComp marketComp) {
        var allowedFen = new HashSet<Long>();
        var allowedYuan = new HashSet<Long>();
        var allowedPcts = new HashSet<Double>(List.of(25.0, 50.0, 75.0, 80.0, 90.0));

        addMoney(allowedFen, allowedYuan, quote.medianFen());
        addMoney(allowedFen, allowedYuan, quote.q25Fen());
        addMoney(allowedFen, allowedYuan, quote.q75Fen());
        addMoney(allowedFen, allowedYuan, quote.q75Fen() - quote.q25Fen());
        addMoney(allowedFen, allowedYuan, quote.medianFen() - quote.q25Fen());
        addMoney(allowedFen, allowedYuan, quote.q75Fen() - quote.medianFen());

        if (factors != null) {
            if (factors.baselineMedianFen() != null) {
                addMoney(allowedFen, allowedYuan, factors.baselineMedianFen());
                long diff = Math.abs(quote.medianFen() - factors.baselineMedianFen());
                addMoney(allowedFen, allowedYuan, diff);
                if (factors.baselineMedianFen() > 0) {
                    allowedPcts.add(diff * 100.0 / factors.baselineMedianFen());
                }
            }
            addFactorPoints(allowedFen, allowedYuan, allowedPcts, factors.conditionLadder(), quote.medianFen(), factors.baselineMedianFen());
            addFactorPoints(allowedFen, allowedYuan, allowedPcts, factors.defectLadder(), quote.medianFen(), factors.baselineMedianFen());
        }

        if (marketComp != null && marketComp.activeCount() > 0) {
            addMoney(allowedFen, allowedYuan, marketComp.minPriceFen());
            addMoney(allowedFen, allowedYuan, marketComp.medianPriceFen());
            addMoney(allowedFen, allowedYuan, marketComp.maxPriceFen());
            if (marketComp.minPriceFen() != null) {
                addMoney(allowedFen, allowedYuan, Math.abs(quote.medianFen() - marketComp.minPriceFen()));
                if (quote.medianFen() > 0) {
                    allowedPcts.add(Math.abs(quote.medianFen() - marketComp.minPriceFen()) * 100.0 / quote.medianFen());
                }
            }
            if (marketComp.medianPriceFen() != null) {
                addMoney(allowedFen, allowedYuan, Math.abs(quote.medianFen() - marketComp.medianPriceFen()));
                if (quote.medianFen() > 0) {
                    allowedPcts.add(Math.abs(quote.medianFen() - marketComp.medianPriceFen()) * 100.0 / quote.medianFen());
                }
            }
            if (marketComp.maxPriceFen() != null) {
                addMoney(allowedFen, allowedYuan, Math.abs(quote.medianFen() - marketComp.maxPriceFen()));
                if (marketComp.minPriceFen() != null) {
                    addMoney(allowedFen, allowedYuan, marketComp.maxPriceFen() - marketComp.minPriceFen());
                }
            }
        }

        // 1. Check Chinese multiplier expressions (e.g., 1万 / 4.2千)
        var multMatcher = MULT_MONEY_PATTERN.matcher(text);
        while (multMatcher.find()) {
            try {
                BigDecimal base = new BigDecimal(multMatcher.group(1));
                BigDecimal mult = "万".equals(multMatcher.group(2)) ? BigDecimal.valueOf(10000) : BigDecimal.valueOf(1000);
                long yuan = base.multiply(mult).setScale(0, RoundingMode.HALF_UP).longValueExact();
                if (!allowedYuan.contains(yuan)) return false;
            } catch (Exception e) {
                return false;
            }
        }

        // 2. Check all explicit currency / price expressions
        for (var pattern : List.of(CURRENCY_PREFIX_PATTERN, CURRENCY_SUFFIX_PATTERN, PRICE_KEYWORD_PATTERN)) {
            var m = pattern.matcher(text);
            while (m.find()) {
                if (!isAllowedMoney(m.group(1), allowedFen, allowedYuan)) return false;
            }
        }

        // 3. Check percentages
        var pctMatcher = PERCENT_PATTERN.matcher(text);
        while (pctMatcher.find()) {
            try {
                double pct = Double.parseDouble(pctMatcher.group(1));
                boolean matched = allowedPcts.stream().anyMatch(a -> Math.abs(a - pct) <= 1.05);
                if (!matched) return false;
            } catch (NumberFormatException e) {
                return false;
            }
        }

        // 4. Check remaining standalone numbers (prevent unprefixed fabricated prices like "4550" or "99999")
        var allowedMeta = collectMetaNumbers(facts, quote, factors, marketComp);
        String scrubbed = PERCENT_PATTERN.matcher(text).replaceAll(" ");
        if (quote.sampleVersion() != null && !quote.sampleVersion().isEmpty()) {
            scrubbed = scrubbed.replace(quote.sampleVersion(), " ");
        }
        if (quote.asOf() != null && !quote.asOf().isEmpty()) {
            scrubbed = scrubbed.replace(quote.asOf(), " ");
        }
        var numMatcher = STANDALONE_NUMBER_PATTERN.matcher(scrubbed);
        while (numMatcher.find()) {
            String raw = numMatcher.group(1).replace(",", "");
            if (isAllowedMoney(raw, allowedFen, allowedYuan)) continue;
            if (!raw.contains(".")) {
                try {
                    long val = Long.parseLong(raw);
                    if (allowedMeta.contains(val)) continue;
                } catch (NumberFormatException ignored) {}
            }
            return false;
        }

        return true;
    }

    private static void addFactorPoints(Set<Long> allowedFen, Set<Long> allowedYuan, Set<Double> allowedPcts,
                                        List<PriceFactorPoint> points, long currentMedianFen, Long baselineMedianFen) {
        if (points == null) return;
        Long noneMedian = null;
        for (var p : points) {
            if ("NONE".equals(p.key()) && p.medianFen() != null) noneMedian = p.medianFen();
        }
        for (var p : points) {
            if (p.medianFen() != null) {
                addMoney(allowedFen, allowedYuan, p.medianFen());
                addMoney(allowedFen, allowedYuan, Math.abs(p.medianFen() - currentMedianFen));
            }
            if (p.deltaFen() != null) {
                long absDelta = Math.abs(p.deltaFen());
                addMoney(allowedFen, allowedYuan, absDelta);
                if (baselineMedianFen != null && baselineMedianFen > 0) {
                    allowedPcts.add(absDelta * 100.0 / baselineMedianFen);
                }
                if (noneMedian != null && noneMedian > 0) {
                    allowedPcts.add(absDelta * 100.0 / noneMedian);
                }
            }
        }
    }

    private static void addMoney(Set<Long> allowedFen, Set<Long> allowedYuan, Long fen) {
        if (fen == null || fen < 0) return;
        allowedFen.add(fen);
        allowedYuan.add(DraftRules.roundYuan(fen));
        allowedYuan.add(fen / 100L);
    }

    private static boolean isAllowedMoney(String rawNumber, Set<Long> allowedFen, Set<Long> allowedYuan) {
        String clean = rawNumber.replace(",", "");
        try {
            if (!clean.contains(".")) {
                long val = Long.parseLong(clean);
                return allowedYuan.contains(val) || allowedFen.contains(val);
            }
            BigDecimal bd = new BigDecimal(clean);
            long fen = bd.multiply(BigDecimal.valueOf(100)).setScale(0, RoundingMode.HALF_UP).longValueExact();
            if (allowedFen.contains(fen)) return true;
            if (bd.stripTrailingZeros().scale() <= 0) {
                return allowedYuan.contains(bd.longValueExact());
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    private static Set<Long> collectMetaNumbers(Facts facts, Quote quote, PriceFactors factors, MarketComp marketComp) {
        var set = new HashSet<Long>(List.of(0L, 1L, 2L, 3L, 4L, 5L, 25L, 50L, 75L, 90L));
        if (quote != null) {
            set.add((long) quote.count());
            addTokens(set, quote.asOf());
            addTokens(set, quote.sampleVersion());
        }
        if (marketComp != null) {
            set.add((long) marketComp.activeCount());
        }
        if (factors != null) {
            if (factors.conditionLadder() != null) factors.conditionLadder().forEach(p -> set.add((long) p.count()));
            if (factors.defectLadder() != null) factors.defectLadder().forEach(p -> set.add((long) p.count()));
        }
        if (facts != null) {
            addTokens(set, facts.skuLabel());
            if (facts.facts() != null) {
                for (var f : facts.facts()) {
                    if (f.options() != null) {
                        for (var o : f.options()) addTokens(set, o.label());
                    }
                }
            }
        }
        return set;
    }

    private static void addTokens(Set<Long> set, String text) {
        if (text == null || text.isEmpty()) return;
        var m = INTEGER_TOKEN_PATTERN.matcher(text);
        while (m.find()) {
            try { set.add(Long.parseLong(m.group())); } catch (NumberFormatException ignored) {}
        }
    }
}
