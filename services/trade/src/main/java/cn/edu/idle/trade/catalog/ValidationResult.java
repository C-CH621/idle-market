package cn.edu.idle.trade.catalog;

import java.util.List;

public record ValidationResult(boolean valid, String catalogVersion, String category, String skuId,
                               List<FieldError> errors) {
    public record Choice(String id, String label) {}
    public record FieldError(String field, String code, String message, List<Choice> allowedValues) {}
}
