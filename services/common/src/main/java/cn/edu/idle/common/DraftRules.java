package cn.edu.idle.common;

import cn.edu.idle.common.AiContracts.*;
import java.util.*;
import java.util.regex.*;

/**
 * Pure deterministic rules for draft styles, compliance audit, and grounded quote summaries.
 * Operates strictly on HTTP contract DTOs with zero database or service dependencies.
 */
public final class DraftRules {
    public static final String STYLE_OBJECTIVE = "objective";
    public static final String STYLE_SINCERE = "sincere";
    public static final String STYLE_CONCISE = "concise";
    public static final Set<String> ALLOWED_STYLES = Set.of(STYLE_OBJECTIVE, STYLE_SINCERE, STYLE_CONCISE);

    private static final List<String> FORBIDDEN_CLAIMS = List.of(
        "全新未拆", "未拆封", "官翻保修", "官方质保", "官方在保",
        "保证无修", "保证无维修", "绝对无瑕", "全新无瑕",
        "包退包换", "假一赔十", "保证成交", "必卖", "稳赚", "包出"
    );

    private static final List<String> UNBACKED_PROMISES = List.of(
        "包邮", "保修", "质保", "七天无理由", "7天无理由", "无理由退货"
    );

    private static final List<String> NEGATION_PREFIXES = List.of(
        "不", "无", "非", "未", "没有", "不含", "不带", "缺少", "不配", "不支持", "不提供"
    );

    private static final List<String> DEFECT_DENIAL_WORDS = List.of(
        "无瑕", "无瑕疵", "完美无瑕", "全新无瑕", "零瑕疵", "无任何瑕疵",
        "外观完美", "未发现明显瑕疵", "无明显瑕疵"
    );

    private static final Map<String, List<String>> SPECIFIC_DEFECT_CONTRADICTIONS = Map.of(
        "frame_dent", List.of("无磕碰", "没有磕碰", "零磕碰", "边框完美"),
        "screen_scratch", List.of("屏幕无划痕", "无屏幕划痕", "屏幕完美", "无划痕"),
        "case_scratch", List.of("外壳无划痕", "无外壳划痕", "机身无划痕", "无划痕"),
        "bright_pixel", List.of("无亮点", "屏幕完美", "无坏点"),
        "camera_fault", List.of("摄像头正常", "拍照正常", "镜头完好"),
        "hinge_loose", List.of("转轴紧实", "转轴正常", "转轴无松动")
    );

    private static final Map<String, List<String>> CATEGORY_ACCESSORIES = Map.of(
        "phone", List.of("充电头", "数据线", "原包装"),
        "laptop", List.of("电源适配器", "电脑包", "原包装"),
        "pad", List.of("充电器", "手写笔", "键盘保护套", "原包装")
    );

    private static final List<String> NO_ACCESSORY_FABRICATIONS = List.of(
        "配件齐全", "全套配件", "箱说全", "原盒", "带原盒", "含原盒",
        "送充电头", "送充电器", "送数据线", "带原包装", "含原包装", "配电源适配器", "送电脑包", "带手写笔"
    );

    private static final List<String> DELIVERY_KEYWORDS = List.of(
        "交付", "面交", "当面", "验机", "快递", "邮寄", "发货", "自提", "同城", "顺丰", "交易方式"
    );

    private static final Pattern CAPACITY_PATTERN = Pattern.compile("(?<![0-9])(8|12|16|24|32|64|128|256|512)\\s*GB(?![0-9A-Za-z])|(?<![0-9])(1|2)\\s*TB(?![0-9A-Za-z])", Pattern.CASE_INSENSITIVE);
    private static final Pattern BATTERY_PCT_PATTERN = Pattern.compile("电池(?:健康)?(?:度|率)?[为是：:\\s]*([0-9]{2,3})\\s*%");

    public record AuditOutcome(boolean passed, List<AuditItem> items, String summary) {}

    private DraftRules() {}

    public static String normalizeStyle(String style) {
        if (style == null || style.isBlank()) return STYLE_OBJECTIVE;
        String trimmed = style.strip();
        if (!ALLOWED_STYLES.contains(trimmed)) {
            throw new ApiException(400, "INVALID_STYLE", "文案风格仅支持 objective / sincere / concise");
        }
        return trimmed;
    }

    public static String styleLabel(String style) {
        return switch (normalizeStyle(style)) {
            case STYLE_SINCERE -> "自用真诚";
            case STYLE_CONCISE -> "极简速出";
            default -> "客观参数";
        };
    }

    public static String factLine(Fact fact) {
        return fact.label() + "：" + String.join("、", fact.options().stream().map(Choice::label).toList()) + "。";
    }

    public static DraftText styledTemplate(Facts facts, String style) {
        String normalized = normalizeStyle(style);
        return switch (normalized) {
            case STYLE_SINCERE -> buildSincereTemplate(facts);
            case STYLE_CONCISE -> buildConciseTemplate(facts);
            default -> buildObjectiveTemplate(facts);
        };
    }

    private static DraftText buildObjectiveTemplate(Facts facts) {
        var configParts = new ArrayList<String>();
        var stateParts = new ArrayList<String>();
        var defectAndAccParts = new ArrayList<String>();

        if (facts.facts() != null) {
            for (var fact : facts.facts()) {
                String value = joinedOptionLabels(fact);
                if (value.isEmpty()) continue;
                String item = fact.label() + "：" + value;
                if ("configuration".equals(fact.kind())) {
                    configParts.add(item);
                } else if (isSuffix(fact, ".defects") || isSuffix(fact, ".accessories")) {
                    defectAndAccParts.add(item);
                } else {
                    stateParts.add(item);
                }
            }
        }

        var lines = new ArrayList<String>();
        if (!configParts.isEmpty()) {
            lines.add("【设备配置】" + String.join("｜", configParts));
        }
        if (!stateParts.isEmpty()) {
            lines.add("【成色与状态】" + String.join("｜", stateParts));
        }
        if (!defectAndAccParts.isEmpty()) {
            lines.add("【瑕疵与配件】" + String.join("｜", defectAndAccParts));
        }
        lines.add("支持当面验机交易，核实无误后确认收货。");

        String title = (facts.skuLabel() == null || facts.skuLabel().isBlank()
            ? coreModelName(facts) : facts.skuLabel()) + " 二手转让";
        return new DraftText(title, String.join("\n", lines));
    }

    private static DraftText buildSincereTemplate(Facts facts) {
        String model = coreModelName(facts);
        String brand = firstOptionLabel(findFactBySuffix(facts, ".brand"));
        String brandModel = combineBrandAndModel(brand, model);
        String compactSpec = buildCompactSpec(facts, "+");
        String title = compactSpec.isEmpty()
            ? "个人自用 " + model + " 诚心出"
            : "个人自用 " + model + " " + compactSpec + " 诚心出";

        var specDetails = new ArrayList<String>();
        if (facts.facts() != null) {
            for (var fact : facts.facts()) {
                if (!"configuration".equals(fact.kind())) continue;
                if (isSuffix(fact, ".brand") || isSuffix(fact, ".model")) continue;
                String value = joinedOptionLabels(fact);
                if (!value.isEmpty()) specDetails.add(value);
            }
        }

        var p1 = new StringBuilder();
        p1.append("自用的一台 ").append(brandModel);
        if (!specDetails.isEmpty()) {
            p1.append("（").append(String.join(" / ", specDetails)).append("）");
        }
        p1.append("，平时使用比较爱惜");

        var knownStates = new ArrayList<String>();
        var unknownStates = new ArrayList<String>();
        if (facts.facts() != null) {
            for (var fact : facts.facts()) {
                if ("configuration".equals(fact.kind()) || isSuffix(fact, ".defects") || isSuffix(fact, ".accessories")) {
                    continue;
                }
                String value = joinedOptionLabels(fact);
                if (value.isEmpty()) continue;
                if (isUnknownFact(fact)) {
                    unknownStates.add(fact.label() + "：" + value);
                } else if (isSuffix(fact, ".condition")) {
                    knownStates.add("明显痕迹".equals(value) ? "外观有明显痕迹" : "成色" + value);
                } else if (isSuffix(fact, ".battery")) {
                    knownStates.add("电池健康 " + value);
                } else if (isSuffix(fact, ".endurance")) {
                    knownStates.add("续航表现 " + value);
                } else if (isSuffix(fact, ".repair")) {
                    knownStates.add("无已知维修".equals(value) ? "无已知维修记录" : "有" + value + "记录");
                } else if (isSuffix(fact, ".keyboard")) {
                    knownStates.add("正常".equals(value) ? "键盘手感与输入正常" : "键盘存在" + value);
                } else {
                    knownStates.add(fact.label() + value);
                }
            }
        }
        if (!knownStates.isEmpty()) {
            p1.append("，").append(String.join("，", knownStates));
        }
        p1.append("。");
        if (!unknownStates.isEmpty()) {
            p1.append("另外如实说明，").append(String.join("，", unknownStates)).append("，不做额外保证。");
        }

        var p2 = new StringBuilder();
        Fact defectsFact = findFactBySuffix(facts, ".defects");
        if (defectsFact != null && defectsFact.options() != null && !defectsFact.options().isEmpty()) {
            var actualDefects = defectsFact.options().stream()
                .filter(o -> o.id() != null && !o.id().endsWith(".none"))
                .map(Choice::label)
                .toList();
            if (!actualDefects.isEmpty()) {
                p2.append("瑕疵方面提前说明：存在").append(String.join("、", actualDefects))
                    .append("，介意的朋友请谨慎考虑；");
            } else {
                p2.append("整体外观与功能检查下来未发现明显瑕疵；");
            }
        }
        Fact accessoriesFact = findFactBySuffix(facts, ".accessories");
        if (accessoriesFact != null && accessoriesFact.options() != null && !accessoriesFact.options().isEmpty()) {
            var actualAcc = accessoriesFact.options().stream()
                .filter(o -> o.id() != null && !o.id().endsWith(".none"))
                .map(Choice::label)
                .toList();
            if (!actualAcc.isEmpty()) {
                p2.append("随机器附带").append(String.join("、", actualAcc)).append("。");
            } else {
                p2.append("本次为单机出（无配件）。");
            }
        }

        var paragraphs = new ArrayList<String>();
        paragraphs.add(p1.toString());
        if (!p2.isEmpty()) paragraphs.add(p2.toString());
        paragraphs.add("以上情况均按实描述，有意向欢迎随时沟通看细节，支持当面验机交易。");
        return new DraftText(title, String.join("\n", paragraphs));
    }

    private static DraftText buildConciseTemplate(Facts facts) {
        String model = coreModelName(facts);
        String compactSpec = buildCompactSpec(facts, "/");
        String title = compactSpec.isEmpty()
            ? "急出 " + model
            : "急出 " + model + " " + compactSpec;

        var line1 = new ArrayList<String>();
        var line2 = new ArrayList<String>();
        if (facts.facts() != null) {
            for (var fact : facts.facts()) {
                String value = joinedOptionLabels(fact);
                if (value.isEmpty()) continue;
                if ("configuration".equals(fact.kind())) {
                    line1.add(value);
                } else if (isSuffix(fact, ".defects")) {
                    boolean hasActual = fact.options().stream().anyMatch(o -> o.id() != null && !o.id().endsWith(".none"));
                    line2.add(hasActual ? "瑕疵：" + value : value);
                } else if (isSuffix(fact, ".accessories")) {
                    boolean hasActual = fact.options().stream().anyMatch(o -> o.id() != null && !o.id().endsWith(".none"));
                    line2.add(hasActual ? "配件：" + value : "单机无配件");
                } else if (isUnknownFact(fact)) {
                    line2.add(fact.label() + "：" + value);
                } else if (isSuffix(fact, ".condition")) {
                    line2.add(value);
                } else if (isSuffix(fact, ".battery")) {
                    line2.add("电池健康 " + value);
                } else if (isSuffix(fact, ".endurance")) {
                    line2.add("续航 " + value);
                } else if (isSuffix(fact, ".keyboard")) {
                    line2.add("正常".equals(value) ? "键盘正常" : "键盘" + value);
                } else {
                    line2.add(value);
                }
            }
        }

        var lines = new ArrayList<String>();
        if (!line1.isEmpty()) lines.add(String.join("｜", line1));
        if (!line2.isEmpty()) lines.add(String.join("｜", line2));
        lines.add("价格可聊，支持面交验机。");
        return new DraftText(title, String.join("\n", lines));
    }

    private static boolean isSuffix(Fact fact, String suffix) {
        return fact != null && fact.fieldId() != null && fact.fieldId().endsWith(suffix);
    }

    private static boolean isUnknownFact(Fact fact) {
        return fact != null && fact.options() != null && fact.options().stream().anyMatch(o ->
            (o.id() != null && o.id().endsWith(".unknown")) || (o.label() != null && o.label().contains("未知")));
    }

    private static String joinedOptionLabels(Fact fact) {
        if (fact == null || fact.options() == null || fact.options().isEmpty()) return "";
        return String.join("、", fact.options().stream().map(Choice::label).filter(Objects::nonNull).toList());
    }

    private static String firstOptionLabel(Fact fact) {
        if (fact == null || fact.options() == null || fact.options().isEmpty()) return "";
        String label = fact.options().getFirst().label();
        return label == null ? "" : label.strip();
    }

    private static String combineBrandAndModel(String brand, String model) {
        if (brand == null || brand.isBlank()) return model;
        if (model == null || model.isBlank()) return brand;
        String lowerBrand = brand.toLowerCase(Locale.ROOT);
        String lowerModel = model.toLowerCase(Locale.ROOT);
        if (lowerModel.startsWith(lowerBrand)
            || ("华为".equals(brand) && lowerModel.startsWith("huawei"))
            || ("小米".equals(brand) && lowerModel.startsWith("xiaomi"))
            || ("戴尔".equals(brand) && lowerModel.startsWith("dell"))) {
            return model;
        }
        return brand + " " + model;
    }

    private static String buildCompactSpec(Facts facts, String sep) {
        String ram = shortenCapacity(firstOptionLabel(findFactBySuffix(facts, ".ram")));
        String storage = shortenCapacity(firstOptionLabel(findFactBySuffix(facts, ".storage")));
        if (storage.isEmpty()) {
            storage = shortenCapacity(firstOptionLabel(findFactBySuffix(facts, ".disk")));
        }
        if (!ram.isEmpty() && !storage.isEmpty()) return ram + sep + storage;
        return !ram.isEmpty() ? ram : storage;
    }

    private static String shortenCapacity(String raw) {
        if (raw == null || raw.isBlank()) return "";
        String cleaned = raw.replaceAll("(?i)\\s*SSD$", "").strip();
        cleaned = cleaned.replaceAll("(?i)\\s*GB$", "G");
        cleaned = cleaned.replaceAll("(?i)\\s*TB$", "T");
        return cleaned;
    }

    public static String formatYuan(long fen) {
        return String.format(Locale.US, "%,d", roundYuan(fen));
    }

    public static PriceStrategy strategyOf(Quote quote) {
        if (quote == null || quote.medianFen() == null || quote.q25Fen() == null || quote.q75Fen() == null) {
            return null;
        }
        return new PriceStrategy(quote.q25Fen(), quote.medianFen(), quote.q75Fen());
    }

    public static long roundYuan(long fen) {
        return fen >= 0 ? (fen + 50L) / 100L : -((-fen + 50L) / 100L);
    }

    public static String deterministicQuoteExplanation(Quote quote, PriceFactors factors, MarketComp marketComp) {
        if (quote == null || quote.count() < 5 || quote.medianFen() == null) {
            return "同配置近期成交记录较少，建议结合成色自主定价。";
        }
        var sb = new StringBuilder();
        sb.append("近 90 天同款同成色成交参考中位价 ¥").append(formatYuan(quote.medianFen()))
            .append("（常见区间 ¥").append(formatYuan(quote.q25Fen()))
            .append("～¥").append(formatYuan(quote.q75Fen())).append("）");
        if (factors != null && factors.baselineMedianFen() != null) {
            long diffFen = quote.medianFen() - factors.baselineMedianFen();
            if (diffFen < 0) {
                sb.append("，较近新无瑕基准低 ¥").append(formatYuan(-diffFen));
            } else if (diffFen == 0) {
                sb.append("，与近新无瑕基准持平");
            }
        }
        if (marketComp != null) {
            if (marketComp.activeCount() > 0 && marketComp.minPriceFen() != null) {
                sb.append("；当前同款在售 ").append(marketComp.activeCount())
                    .append(" 件（最低 ¥").append(formatYuan(marketComp.minPriceFen())).append("）");
            } else {
                sb.append("；当前暂无同款在售竞品");
            }
        }
        sb.append("。");
        return sb.toString();
    }

    public static String coreModelName(Facts facts) {
        if (facts.facts() != null) {
            for (var fact : facts.facts()) {
                if (fact.fieldId() != null && fact.fieldId().endsWith(".model") && fact.options() != null && !fact.options().isEmpty()) {
                    return fact.options().getFirst().label();
                }
            }
        }
        String skuLabel = facts.skuLabel() == null ? "" : facts.skuLabel();
        int sep = skuLabel.indexOf(" · ");
        return sep > 0 ? skuLabel.substring(0, sep).strip() : skuLabel.strip();
    }

    public static AuditOutcome audit(Facts facts, Quote quote, String rawTitle, String rawDescription, Long priceFen) {
        return audit(facts, quote, rawTitle, rawDescription, priceFen, true);
    }

    public static AuditOutcome audit(Facts facts, Quote quote, String rawTitle, String rawDescription, Long priceFen, boolean includePriceCheck) {
        String title = rawTitle == null ? "" : rawTitle.strip();
        String description = rawDescription == null ? "" : rawDescription.strip();
        String combined = title + "\n" + description;
        var items = new ArrayList<AuditItem>();

        // 1. Title check
        String modelName = coreModelName(facts);
        boolean titleHasWarn = false;
        if (title.isEmpty()) {
            items.add(new AuditItem("WARN", "title", "商品标题为空，请补充包含核心机型名「" + modelName + "」的标题。"));
            titleHasWarn = true;
        } else {
            if (title.length() > 160) {
                items.add(new AuditItem("WARN", "title", "商品标题超过 160 字上限，请精简后再发布。"));
                titleHasWarn = true;
            }
            if (!modelName.isEmpty() && !title.toLowerCase(Locale.ROOT).contains(modelName.toLowerCase(Locale.ROOT))) {
                items.add(new AuditItem("WARN", "title", "标题未包含核心机型名「" + modelName + "」，建议补充以便准确匹配。"));
                titleHasWarn = true;
            }
            String titleClaim = findForbiddenClaim(title);
            if (titleClaim != null) {
                items.add(new AuditItem("WARN", "title", "标题包含虚假或夸大宣传词「" + titleClaim + "」，请客观描述。"));
                titleHasWarn = true;
            }
            String titleSpecConflict = findConfigSpecConflict(title, facts);
            if (titleSpecConflict != null) {
                items.add(new AuditItem("WARN", "title", "标题中的配置参数「" + titleSpecConflict + "」与已选 SKU 配置不一致。"));
                titleHasWarn = true;
            }
        }
        if (!titleHasWarn) {
            items.add(new AuditItem("PASS", "title", "标题长度合规，已包含核心机型名且无夸大宣传词。"));
        }

        // 2. Description length, forbidden claims, unbacked promises & config specs
        boolean descHasWarn = false;
        if (description.length() < 20) {
            items.add(new AuditItem("WARN", "description", "商品详情少于 20 字，请补充设备状态、配件及交付说明。"));
            descHasWarn = true;
        } else if (description.length() > 4000) {
            items.add(new AuditItem("WARN", "description", "商品详情超过 4000 字上限，请精简后再发布。"));
            descHasWarn = true;
        }
        String descClaim = findForbiddenClaim(description);
        if (descClaim != null) {
            items.add(new AuditItem("WARN", "description", "详情包含绝对化或虚假宣传词「" + descClaim + "」，请删除并客观陈述。"));
            descHasWarn = true;
        }
        String unbackedPromise = findUnbackedPromise(combined);
        if (unbackedPromise != null) {
            items.add(new AuditItem("WARN", "description", "文案包含未勾选的附加承诺「" + unbackedPromise + "」，建议删除或明确说明不含。"));
            descHasWarn = true;
        }
        String descSpecConflict = findConfigSpecConflict(description, facts);
        if (descSpecConflict != null) {
            items.add(new AuditItem("WARN", "description", "详情中的配置参数「" + descSpecConflict + "」与已选 SKU 配置不一致。"));
            descHasWarn = true;
        }
        String fabricatedBattery = findFabricatedBatteryPercent(combined, facts);
        if (fabricatedBattery != null) {
            items.add(new AuditItem("WARN", "description", "文案包含未经字典选项佐证的电池比例「" + fabricatedBattery + "」，请与所选电池档位保持一致。"));
            descHasWarn = true;
        }

        // 3. Defects disclosure & contradiction
        Fact defectsFact = findFactBySuffix(facts, ".defects");
        if (defectsFact != null && defectsFact.options() != null) {
            var actualDefects = defectsFact.options().stream()
                .filter(o -> o.id() != null && !o.id().endsWith(".none"))
                .toList();
            if (!actualDefects.isEmpty()) {
                boolean defectWarn = false;
                var missingDefects = actualDefects.stream()
                    .map(Choice::label)
                    .filter(label -> !description.contains(label))
                    .toList();
                if (!missingDefects.isEmpty()) {
                    items.add(new AuditItem("WARN", "defects", "详情遗漏了已选瑕疵：" + String.join("、", missingDefects) + "，请如实写明。"));
                    defectWarn = true;
                }
                String denial = findFirstContaining(combined, DEFECT_DENIAL_WORDS);
                if (denial == null) {
                    for (var defect : actualDefects) {
                        String suffix = optionSuffix(defect.id());
                        var contradictions = SPECIFIC_DEFECT_CONTRADICTIONS.getOrDefault(suffix, List.of());
                        denial = findFirstContaining(combined, contradictions);
                        if (denial != null) break;
                    }
                }
                if (denial != null) {
                    items.add(new AuditItem("WARN", "defects", "文案出现与已选瑕疵矛盾的表述「" + denial + "」，请修正。"));
                    defectWarn = true;
                }
                if (!defectWarn) {
                    items.add(new AuditItem("PASS", "defects", "已如实披露全部已选瑕疵（"
                        + String.join("、", actualDefects.stream().map(Choice::label).toList()) + "），未发现矛盾表述。"));
                }
            } else {
                items.add(new AuditItem("PASS", "defects", "瑕疵描述与“未发现明显瑕疵”选项一致。"));
            }
        }

        // 4. Unknown fields retention & contradiction
        var unknownFacts = facts.facts() == null ? List.<Fact>of() : facts.facts().stream()
            .filter(f -> f.options() != null && f.options().stream().anyMatch(o ->
                (o.id() != null && o.id().endsWith(".unknown")) || (o.label() != null && o.label().contains("未知"))))
            .toList();
        if (!unknownFacts.isEmpty()) {
            boolean unknownWarn = false;
            boolean hasUnknownWord = description.contains("未知") || description.contains("未检测");
            for (var uf : unknownFacts) {
                String contradiction = findUnknownContradiction(combined, uf);
                if (contradiction != null) {
                    items.add(new AuditItem("WARN", "unknown", "已选「" + uf.label() + "：未知」，但文案出现矛盾表述「" + contradiction + "」，请改回未知/未检测。"));
                    unknownWarn = true;
                    continue;
                }
                String subject = unknownSubjectKeyword(uf);
                if (!hasUnknownWord || (!subject.isEmpty() && !description.contains(subject))) {
                    items.add(new AuditItem("WARN", "unknown", "已选「" + uf.label() + "：未知」，请在详情中明确保留“" + uf.label() + "”为“未知/未检测”的表述。"));
                    unknownWarn = true;
                }
            }
            if (!unknownWarn) {
                items.add(new AuditItem("PASS", "unknown", "全部未知项均已如实保留“未知/未检测”表述，无矛盾承诺。"));
            }
        }

        // 5. Accessories consistency
        Fact accessoriesFact = findFactBySuffix(facts, ".accessories");
        if (accessoriesFact != null && accessoriesFact.options() != null) {
            boolean accWarn = false;
            var actualAccessories = accessoriesFact.options().stream()
                .filter(o -> o.id() != null && !o.id().endsWith(".none"))
                .toList();
            var selectedLabels = actualAccessories.stream().map(Choice::label).collect(java.util.stream.Collectors.toSet());
            if (!actualAccessories.isEmpty()) {
                var missingAcc = actualAccessories.stream()
                    .map(Choice::label)
                    .filter(label -> !description.contains(label))
                    .toList();
                if (!missingAcc.isEmpty()) {
                    items.add(new AuditItem("WARN", "accessories", "详情未提及已选配件：" + String.join("、", missingAcc) + "，建议补充。"));
                    accWarn = true;
                }
            } else {
                String fakeClaim = findUnnegatedPhrase(combined, NO_ACCESSORY_FABRICATIONS);
                if (fakeClaim != null) {
                    items.add(new AuditItem("WARN", "accessories", "已选“无配件”，但文案出现「" + fakeClaim + "」，请与实际配件保持一致。"));
                    accWarn = true;
                }
            }
            var allCategoryAcc = CATEGORY_ACCESSORIES.getOrDefault(facts.category(), List.of());
            for (String candidate : allCategoryAcc) {
                if (!selectedLabels.contains(candidate) && containsUnnegated(combined, candidate)) {
                    items.add(new AuditItem("WARN", "accessories", "文案提及了未勾选的配件「" + candidate + "」，请删除或核对配件选择。"));
                    accWarn = true;
                    break;
                }
            }
            if (!accWarn) {
                items.add(new AuditItem("PASS", "accessories", "配件说明与所选记录一致，未编造未选配件。"));
            }
        }

        // 6. Price deviation check
        if (includePriceCheck) {
            if (priceFen == null) {
                items.add(new AuditItem("INFO", "price", "尚未填写售价，填写后可自动核对与近期行情中位价的偏离幅度。"));
            } else if (quote == null || quote.medianFen() == null || quote.medianFen() <= 0) {
                items.add(new AuditItem("INFO", "price", "当前配置近期成交记录较少，暂无行情中位价参考，建议结合成色自主定价。"));
            } else {
                long median = quote.medianFen();
                long diff = priceFen - median;
                long absDiff = Math.abs(diff);
                long pct = (absDiff * 100L + median / 2L) / median;
                long priceYuan = roundYuan(priceFen);
                long medianYuan = roundYuan(median);
                if (absDiff * 100L > median * 30L) {
                    String direction = diff > 0 ? "高于" : "低于";
                    items.add(new AuditItem("WARN", "price", "当前定价 ¥" + priceYuan + " " + direction
                        + "近期行情中位价（¥" + medianYuan + "）约 " + pct + "%（超过 30%），请核实售价是否合理。"));
                } else {
                    items.add(new AuditItem("PASS", "price", "当前定价 ¥" + priceYuan + " 处于近期行情中位价（¥"
                        + medianYuan + "）±30% 合理范围内。"));
                }
            }
        }

        // 7. Delivery guidance (INFO only, does not fail compliance)
        if (!descHasWarn) {
            boolean hasDelivery = DELIVERY_KEYWORDS.stream().anyMatch(description::contains);
            if (hasDelivery) {
                items.add(new AuditItem("PASS", "delivery", "详情已包含交付或沟通说明。"));
            } else {
                items.add(new AuditItem("INFO", "delivery", "详情暂未说明交付方式（如线下当面验机或快递发货），建议补充以减少沟通成本。"));
            }
        }

        long warnCount = items.stream().filter(i -> "WARN".equals(i.level())).count();
        long infoCount = items.stream().filter(i -> "INFO".equals(i.level())).count();
        boolean passed = warnCount == 0;
        String summary;
        if (passed && infoCount == 0) {
            summary = "发布前合规自检通过，标题、详情与所选商品事实保持一致。";
        } else if (passed) {
            summary = "发布前合规自检通过（另有 " + infoCount + " 条优化提示），可按需补充后确认发布。";
        } else {
            summary = "发现 " + warnCount + " 项需核实的风险提示，请按核对清单修正后再确认发布。";
        }
        return new AuditOutcome(passed, List.copyOf(items), summary);
    }

    private static Fact findFactBySuffix(Facts facts, String suffix) {
        if (facts.facts() == null) return null;
        return facts.facts().stream()
            .filter(f -> f.fieldId() != null && f.fieldId().endsWith(suffix))
            .findFirst().orElse(null);
    }

    private static String optionSuffix(String optionId) {
        if (optionId == null) return "";
        int dot = optionId.lastIndexOf('.');
        return dot >= 0 && dot < optionId.length() - 1 ? optionId.substring(dot + 1) : optionId;
    }

    private static String findForbiddenClaim(String text) {
        return findFirstContaining(text, FORBIDDEN_CLAIMS);
    }

    private static String findUnbackedPromise(String text) {
        return findUnnegatedPhrase(text, UNBACKED_PROMISES);
    }

    private static String findFirstContaining(String text, List<String> candidates) {
        for (String word : candidates) {
            if (text.contains(word)) return word;
        }
        return null;
    }

    private static String findUnnegatedPhrase(String text, List<String> candidates) {
        for (String phrase : candidates) {
            if (containsUnnegated(text, phrase)) return phrase;
        }
        return null;
    }

    static boolean containsUnnegated(String text, String target) {
        int idx = 0;
        while ((idx = text.indexOf(target, idx)) >= 0) {
            String prefix = text.substring(Math.max(0, idx - 4), idx);
            boolean negated = false;
            for (String neg : NEGATION_PREFIXES) {
                if (prefix.endsWith(neg)) {
                    negated = true;
                    break;
                }
            }
            if (!negated) return true;
            idx += target.length();
        }
        return false;
    }

    private static String findUnknownContradiction(String text, Fact unknownFact) {
        String fieldId = unknownFact.fieldId() == null ? "" : unknownFact.fieldId();
        if (fieldId.endsWith(".repair")) {
            return findFirstContaining(text, List.of(
                "无维修", "未拆修", "无拆修", "无已知维修", "没修过", "从没修过", "从未维修",
                "原装未拆", "官方维修", "第三方维修", "保证无修", "保证无维修"
            ));
        }
        if (fieldId.endsWith(".battery")) {
            String word = findFirstContaining(text, List.of(
                "电池正常", "电池完好", "电池健康良好", "90% 及以上", "90%及以上",
                "80%–89%", "80%-89%", "低于 80%", "低于80%"
            ));
            if (word != null) return word;
            var matcher = BATTERY_PCT_PATTERN.matcher(text);
            if (matcher.find()) return matcher.group();
            return null;
        }
        if (fieldId.endsWith(".endurance")) {
            return findFirstContaining(text, List.of(
                "续航正常", "续航极佳", "续航完好", "6 小时及以上", "6小时及以上",
                "3–6 小时", "3-6小时", "不足 3 小时", "不足3小时"
            ));
        }
        if (fieldId.endsWith(".keyboard")) {
            return findFirstContaining(text, List.of(
                "键盘正常", "键盘完好", "按键正常", "按键完好", "键盘无异常", "无磨损"
            ));
        }
        return null;
    }

    private static String unknownSubjectKeyword(Fact unknownFact) {
        String fieldId = unknownFact.fieldId() == null ? "" : unknownFact.fieldId();
        if (fieldId.endsWith(".repair")) return "维修";
        if (fieldId.endsWith(".battery")) return "电池";
        if (fieldId.endsWith(".endurance")) return "续航";
        if (fieldId.endsWith(".keyboard")) return "键盘";
        return unknownFact.label() == null ? "" : unknownFact.label();
    }

    private static String findConfigSpecConflict(String text, Facts facts) {
        if (facts.facts() == null) return null;
        var allowedCapacities = new HashSet<String>();
        var selectedNetwork = new HashSet<String>();
        boolean hasConfigCapacity = false;
        boolean hasNetworkField = false;

        for (var fact : facts.facts()) {
            if (!"configuration".equals(fact.kind()) || fact.options() == null) continue;
            for (var opt : fact.options()) {
                String label = opt.label() == null ? "" : opt.label();
                var m = CAPACITY_PATTERN.matcher(label);
                while (m.find()) {
                    allowedCapacities.add(normalizeCapacity(m.group()));
                    hasConfigCapacity = true;
                }
                if (fact.fieldId() != null && fact.fieldId().endsWith(".network")) {
                    hasNetworkField = true;
                    selectedNetwork.add(label);
                }
            }
        }
        if (facts.skuLabel() != null) {
            var m = CAPACITY_PATTERN.matcher(facts.skuLabel());
            while (m.find()) {
                allowedCapacities.add(normalizeCapacity(m.group()));
                hasConfigCapacity = true;
            }
        }

        if (hasConfigCapacity) {
            var m = CAPACITY_PATTERN.matcher(text);
            while (m.find()) {
                String token = normalizeCapacity(m.group());
                if (!allowedCapacities.contains(token)) {
                    return m.group().strip();
                }
            }
        }
        if (hasNetworkField) {
            if (!selectedNetwork.contains("蜂窝版") && containsUnnegated(text, "蜂窝版")) return "蜂窝版";
            if (!selectedNetwork.contains("Wi-Fi 版") && containsUnnegated(text, "Wi-Fi 版")) return "Wi-Fi 版";
        }
        return null;
    }

    private static String normalizeCapacity(String raw) {
        return raw.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
    }

    private static String findFabricatedBatteryPercent(String text, Facts facts) {
        Fact batteryFact = findFactBySuffix(facts, ".battery");
        var matcher = BATTERY_PCT_PATTERN.matcher(text);
        while (matcher.find()) {
            String digits = matcher.group(1);
            if ("100".equals(digits)) return matcher.group();
            if (batteryFact == null || batteryFact.options() == null || batteryFact.options().isEmpty()) {
                return matcher.group();
            }
            String selectedLabel = batteryFact.options().getFirst().label();
            if (selectedLabel == null || !selectedLabel.contains(digits + "%")) {
                return matcher.group();
            }
        }
        return null;
    }
}
