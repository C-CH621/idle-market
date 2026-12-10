package cn.edu.idle.trade.quote;

import cn.edu.idle.common.*;
import cn.edu.idle.common.AiContracts.*;
import cn.edu.idle.trade.catalog.*;
import java.util.*;
import org.springframework.stereotype.Service;

@Service
public class FactsService {
    private final CatalogService catalog;
    // Explicit severity policy: never infer severity from option order or model output.
    private static final Map<String, Integer> SEVERITY = Map.of(
        "none", 0, "screen_scratch", 1, "case_scratch", 1,
        "frame_dent", 2, "hinge_loose", 2, "camera_fault", 3, "bright_pixel", 3);
    private static final List<String> GROUPS = List.of("NONE", "COSMETIC", "STRUCTURAL", "FUNCTIONAL");
    public FactsService(CatalogService catalog) {
        this.catalog = catalog;
        verifyDefectSeverities(catalog);
    }

    private static void verifyDefectSeverities(CatalogService catalog) {
        for (var category : catalog.categories()) {
            var defectFields = category.fields().stream()
                .filter(f -> f.id().endsWith(".defects"))
                .toList();
            if (defectFields.isEmpty()) {
                throw new IllegalStateException("Missing defects field for category: " + category.id());
            }
            for (var field : defectFields) {
                for (var option : field.options()) {
                    var suffix = defectSuffix(option.id());
                    var severity = SEVERITY.get(suffix);
                    if (severity == null || severity < 0 || severity >= GROUPS.size()) {
                        throw new IllegalStateException("Unmapped defect severity for option: " + option.id() + " (suffix=" + suffix + ")");
                    }
                }
            }
        }
    }

    private static String defectSuffix(String optionId) {
        int dot = optionId.lastIndexOf('.');
        if (dot < 0 || dot == optionId.length() - 1) {
            throw new IllegalStateException("Invalid defect option ID: " + optionId);
        }
        return optionId.substring(dot + 1);
    }

    public Facts resolve(SelectionRequest request) {
        if (!catalog.validate(request).valid()) throw new ApiException(422, "INVALID_SELECTIONS", "请补齐并修正商品选项");
        var category = catalog.category(request.category()).orElseThrow();
        var sku = category.skus().stream().filter(s -> s.id().equals(request.skuId())).findFirst().orElseThrow();
        var facts = category.fields().stream().map(f -> new Fact(f.id(), f.label(), f.kind(),
            f.options().stream().filter(o -> request.selections().getOrDefault(f.id(), List.of()).contains(o.id()))
                .map(o -> new Choice(o.id(), o.label())).toList())).toList();
        var selections = new LinkedHashMap<String, List<String>>();
        facts.forEach(f -> selections.put(f.fieldId(), f.options().stream().map(Choice::id).toList()));
        int severity = selections.get(category.id() + ".defects").stream()
            .mapToInt(id -> Objects.requireNonNull(SEVERITY.get(defectSuffix(id)), "Unmapped defect option: " + id))
            .max().orElseThrow();
        var match = new Match(catalog.version(), category.id(), sku.id(), selections.get(category.id() + ".condition").getFirst(), GROUPS.get(severity));
        var resolved = new Facts(category.id(), catalog.version(), sku.id(), sku.label(), Collections.unmodifiableMap(selections), facts, match, null);
        return new Facts(category.id(), catalog.version(), sku.id(), sku.label(), Collections.unmodifiableMap(selections), facts,
            match, DraftRules.styledTemplate(resolved, DraftRules.STYLE_OBJECTIVE));
    }

    public String defectGroup(List<String> defectOptionIds) {
        if (defectOptionIds == null || defectOptionIds.isEmpty()) return "NONE";
        int maxSeverity = 0;
        for (String id : defectOptionIds) {
            if (id == null || id.isBlank()) continue;
            int dot = id.lastIndexOf('.');
            if (dot < 0 || dot == id.length() - 1) continue;
            Integer sev = SEVERITY.get(id.substring(dot + 1));
            if (sev != null && sev > maxSeverity) maxSeverity = sev;
        }
        return GROUPS.get(maxSeverity);
    }

    public List<Choice> conditionOptions(String categoryId) {
        var category = catalog.category(categoryId).orElseThrow(this::invalidMatch);
        return category.fields().stream()
            .filter(f -> f.id().equals(category.id() + ".condition"))
            .findFirst().orElseThrow(this::invalidMatch)
            .options().stream().map(o -> new Choice(o.id(), o.label())).toList();
    }

    public void validateMatch(Match match) {
        var category = catalog.category(match.category()).orElseThrow(() -> invalidMatch());
        if (!catalog.version().equals(match.catalogVersion()) || category.skus().stream().noneMatch(s -> s.id().equals(match.skuId()))
            || category.fields().stream().filter(f -> f.id().equals(category.id() + ".condition"))
                .flatMap(f -> f.options().stream()).noneMatch(o -> o.id().equals(match.condition()))
            || match.defectGroup() == null || !GROUPS.contains(match.defectGroup())) throw invalidMatch();
    }
    private ApiException invalidMatch() { return new ApiException(422, "INVALID_MATCH", "匹配条件不属于当前字典，请重新选择"); }
}
