package cn.edu.idle.trade.catalog;

import cn.edu.idle.common.AiContracts;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import static cn.edu.idle.trade.catalog.Catalog.*;
import static cn.edu.idle.trade.catalog.ValidationResult.*;

@Service
public class CatalogService {
    private final Catalog catalog;

    @Autowired
    public CatalogService(ObjectMapper mapper) throws IOException {
        try (var stream = new ClassPathResource("catalog.json").getInputStream()) {
            catalog = mapper.readValue(stream, Catalog.class);
        }
        verifyDictionary();
    }

    public CatalogService(Catalog catalog) {
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        verifyDictionary();
    }

    public String version() { return catalog.version(); }
    public List<Category> categories() { return List.copyOf(catalog.categories()); }
    public Optional<Category> category(String id) {
        return catalog.categories().stream().filter(c -> c.id().equals(id)).findFirst();
    }
    public List<Choice> categoryChoices() {
        return catalog.categories().stream().map(c -> new Choice(c.id(), c.label())).toList();
    }
    public String supportedCategoryIds(String delimiter) {
        return catalog.categories().stream().map(Category::id).collect(java.util.stream.Collectors.joining(delimiter));
    }
    public AiContracts.CatalogBrief summary() {
        var briefs = catalog.categories().stream().map(c -> {
            var brands = c.fields().stream()
                .filter(f -> f.id().equals(c.id() + ".brand"))
                .findFirst()
                .map(f -> f.options().stream().map(Option::label).toList())
                .orElse(List.of());
            return new AiContracts.CategoryBrief(c.id(), c.label(), brands, c.skus().size());
        }).toList();
        return new AiContracts.CatalogBrief(version(), briefs);
    }
    public List<String> matchingSkuIds(String categoryId, String keyword) {
        if (keyword == null || keyword.isBlank()) return List.of();
        String needle = keyword.strip().toLowerCase(Locale.ROOT);
        var matched = new LinkedHashSet<String>();
        for (var c : catalog.categories()) {
            if (categoryId != null && !categoryId.isEmpty() && !c.id().equals(categoryId)) continue;
            var optionLabels = new HashMap<String, String>();
            for (var f : c.fields()) {
                if ("configuration".equals(f.kind())) {
                    for (var o : f.options()) optionLabels.put(o.id(), o.label().toLowerCase(Locale.ROOT));
                }
            }
            for (var s : c.skus()) {
                boolean hit = s.label().toLowerCase(Locale.ROOT).contains(needle)
                    || s.id().toLowerCase(Locale.ROOT).contains(needle);
                if (!hit && s.configuration() != null) {
                    for (var optId : s.configuration().values()) {
                        String lbl = optionLabels.get(optId);
                        if (lbl != null && lbl.contains(needle)) {
                            hit = true;
                            break;
                        }
                    }
                }
                if (hit) matched.add(s.id());
            }
        }
        return List.copyOf(matched);
    }
    private List<String> values(Map<String, List<String>> selections, String field) {
        var value = selections.get(field);
        return value == null ? List.of() : value;
    }
    private List<Choice> allowed(Category category, Field field, Sku sku, Map<String, List<String>> selections) {
        if (sku != null) {
            return field.options().stream().filter(o -> o.appliesToSkuIds().contains(sku.id()))
                .map(o -> new Choice(o.id(), o.label())).toList();
        }
        var candidates = category.skus().stream().filter(s -> category.fields().stream()
            .filter(f -> f.kind().equals("configuration") && !f.id().equals(field.id()))
            .allMatch(f -> values(selections, f.id()).isEmpty() || values(selections, f.id()).contains(s.configuration().get(f.id()))))
            .map(Sku::id).toList();
        if (candidates.isEmpty()) candidates = category.skus().stream().map(Sku::id).toList();
        var compatible = candidates;
        return field.options().stream().filter(o -> o.appliesToSkuIds().stream().anyMatch(compatible::contains))
            .map(o -> new Choice(o.id(), o.label())).toList();
    }

    public ValidationResult validate(SelectionRequest request) {
        var errors = new ArrayList<FieldError>();
        var found = category(request.category());
        if (found.isEmpty()) {
            errors.add(new FieldError("category", "INVALID_CATEGORY", "品类仅支持 " + supportedCategoryIds(" / "), categoryChoices()));
            return new ValidationResult(false, version(), request.category(), null, errors);
        }
        var category = found.get();
        var selections = request.selections() == null ? Map.<String, List<String>>of() : request.selections();
        if (!version().equals(request.catalogVersion())) {
            errors.add(new FieldError("catalogVersion", "VERSION_MISMATCH", "字典版本已变化，请重新加载选项", List.of(new Choice(version(), version()))));
        }
        var sku = category.skus().stream().filter(s -> s.id().equals(request.skuId())).findFirst().orElse(null);
        if (sku == null) {
            errors.add(new FieldError("skuId", request.skuId() == null || request.skuId().isBlank() ? "REQUIRED" : "INVALID_SKU",
                "请选择该品类下的合法配置 SKU", category.skus().stream().map(s -> new Choice(s.id(), s.label())).toList()));
        }
        var fieldIds = new HashSet<String>();
        category.fields().forEach(f -> fieldIds.add(f.id()));
        for (var fieldId : selections.keySet()) {
            if (!fieldIds.contains(fieldId)) errors.add(new FieldError(fieldId, "UNKNOWN_FIELD", "此字段不属于当前品类，请移除后重新补选",
                category.fields().stream().map(f -> new Choice(f.id(), f.label())).toList()));
        }
        for (var field : category.fields()) {
            var selected = values(selections, field.id());
            var choices = allowed(category, field, sku, selections);
            if (field.required() && selected.isEmpty()) {
                errors.add(new FieldError(field.id(), "REQUIRED", "请补选" + field.label(), choices));
                continue;
            }
            if (field.selection().equals("single") && selected.size() > 1) {
                errors.add(new FieldError(field.id(), "SINGLE_SELECT", field.label() + "只能选择一项", choices));
            }
            if (new HashSet<>(selected).size() != selected.size()) {
                errors.add(new FieldError(field.id(), "DUPLICATE_OPTION", "选项 ID 不能重复", choices));
            }
            for (var id : selected) {
                var option = field.options().stream().filter(o -> o.id().equals(id)).findFirst();
                if (option.isEmpty()) {
                    errors.add(new FieldError(field.id(), "INVALID_OPTION", "包含无效或跨品类选项", choices));
                } else if (sku != null && !option.get().appliesToSkuIds().contains(sku.id())) {
                    errors.add(new FieldError(field.id(), "INCOMPATIBLE_OPTION", "该选项不适用于所选 SKU", choices));
                }
            }
        }
        var matchingSkus = category.skus().stream().filter(s -> category.fields().stream()
            .filter(f -> f.kind().equals("configuration"))
            .allMatch(f -> values(selections, f.id()).isEmpty() || values(selections, f.id()).contains(s.configuration().get(f.id())))).toList();
        if (matchingSkus.isEmpty()) {
            for (var field : category.fields()) if (field.kind().equals("configuration") && !values(selections, field.id()).isEmpty()) {
                errors.add(new FieldError(field.id(), "INCOMPATIBLE_CONFIGURATION", "品牌、型号及配置未组成支持的 SKU", allowed(category, field, sku, selections)));
            }
        }
        for (var group : category.exclusiveGroups()) {
            var selected = values(selections, group.fieldId());
            if (selected.contains(group.exclusiveOptionId()) && group.otherOptionIds().stream().anyMatch(selected::contains)) {
                var field = category.fields().stream().filter(f -> f.id().equals(group.fieldId())).findFirst().orElseThrow();
                errors.add(new FieldError(group.fieldId(), "EXCLUSIVE_OPTIONS", "“无配件 / 未发现明显瑕疵”不能与具体项目同时选择", allowed(category, field, sku, selections)));
            }
        }
        return new ValidationResult(errors.isEmpty(), version(), category.id(), sku == null ? null : sku.id(), List.copyOf(errors));
    }

    private void verifyDictionary() {
        var ids = new HashSet<String>();
        for (var category : catalog.categories()) {
            if (!ids.add(category.id())) throw new IllegalStateException("Duplicate category");
            var skuIds = new HashSet<String>();
            category.skus().forEach(s -> { if (!ids.add(s.id()) || !skuIds.add(s.id())) throw new IllegalStateException("Duplicate SKU"); });
            for (var field : category.fields()) {
                if (!ids.add(field.id()) || !Set.of("single", "multi").contains(field.selection()) || !skuIds.containsAll(field.appliesToSkuIds()))
                    throw new IllegalStateException("Invalid field " + field.id());
                for (var option : field.options()) {
                    if (!ids.add(option.id()) || option.appliesToSkuIds().isEmpty() || !skuIds.containsAll(option.appliesToSkuIds()))
                        throw new IllegalStateException("Invalid option " + option.id());
                }
            }
            for (var sku : category.skus()) for (var field : category.fields()) if (field.kind().equals("configuration")) {
                if (field.options().stream().noneMatch(o -> o.id().equals(sku.configuration().get(field.id())) && o.appliesToSkuIds().contains(sku.id())))
                    throw new IllegalStateException("SKU configuration does not resolve");
            }
            for (var group : category.exclusiveGroups()) {
                var field = category.fields().stream().filter(f -> f.id().equals(group.fieldId())).findFirst().orElseThrow();
                var options = field.options().stream().map(Option::id).toList();
                if (!ids.add(group.id()) || !options.contains(group.exclusiveOptionId()) || !options.containsAll(group.otherOptionIds()))
                    throw new IllegalStateException("Invalid exclusive group");
            }
        }
    }
}
