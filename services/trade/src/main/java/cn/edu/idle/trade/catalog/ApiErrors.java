package cn.edu.idle.trade.catalog;

import java.util.List;
import java.util.Map;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.*;

@RestControllerAdvice(assignableTypes = CatalogController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
class ApiErrors {
    private final CatalogService catalog;
    ApiErrors(CatalogService catalog) { this.catalog = catalog; }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<?> invalidBody() {
        return ResponseEntity.badRequest().body(Map.of("code", "INVALID_JSON", "errors", List.of(
            new ValidationResult.FieldError("$body", "INVALID_JSON", "请求必须为 JSON 对象，selections 中每个字段必须为选项 ID 数组，且不含额外属性", List.of()))));
    }
    @ExceptionHandler(MissingServletRequestParameterException.class)
    ResponseEntity<?> missingCategory() {
        return ResponseEntity.badRequest().body(Map.of("code", "MISSING_CATEGORY", "errors", List.of(
            new ValidationResult.FieldError("category", "REQUIRED", "请提供 category=" + catalog.supportedCategoryIds(" / "), catalog.categoryChoices()))));
    }
}
