package cn.edu.idle.trade.catalog;

import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/trade")
public class CatalogController {
    private final CatalogService catalog;
    public CatalogController(CatalogService catalog) { this.catalog = catalog; }

    @GetMapping("/catalog")
    ResponseEntity<?> catalog(@RequestParam String category) {
        return catalog.category(category).<ResponseEntity<?>>map(c -> ResponseEntity.ok(Map.of(
            "version", catalog.version(), "category", c.id(), "label", c.label(), "fields", c.fields(),
            "skus", c.skus(), "exclusiveGroups", c.exclusiveGroups())))
            .orElseGet(() -> ResponseEntity.badRequest().body(Map.of("code", "INVALID_CATEGORY", "errors", java.util.List.of(
                new ValidationResult.FieldError("category", "INVALID_CATEGORY", "品类仅支持 " + catalog.supportedCategoryIds(" / "), catalog.categoryChoices())))));
    }

    @PostMapping("/catalog/validate")
    ResponseEntity<ValidationResult> validate(@RequestBody SelectionRequest request) {
        var result = catalog.validate(request);
        return ResponseEntity.status(result.valid() ? 200 : 422).body(result);
    }
}
