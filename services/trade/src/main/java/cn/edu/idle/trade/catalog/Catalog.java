package cn.edu.idle.trade.catalog;

import java.util.List;
import java.util.Map;

public record Catalog(String version, String description, List<Category> categories) {
    public record Category(String id, String label, List<Field> fields, List<Sku> skus,
                           List<ExclusiveGroup> exclusiveGroups) {}
    public record Field(String id, String label, String selection, String kind, boolean required,
                        List<String> appliesToSkuIds, List<Option> options) {}
    public record Option(String id, String label, List<String> appliesToSkuIds) {}
    public record Sku(String id, String label, Map<String, String> configuration) {}
    public record ExclusiveGroup(String id, String fieldId, String exclusiveOptionId, List<String> otherOptionIds) {}
}
