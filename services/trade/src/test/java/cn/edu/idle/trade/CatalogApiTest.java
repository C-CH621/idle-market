package cn.edu.idle.trade;

import cn.edu.idle.trade.catalog.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import static org.hamcrest.Matchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CatalogApiTest {
    @Autowired MockMvc http;
    @Autowired ObjectMapper json;
    @Autowired CatalogService catalog;

    private Stream<String> allSkuIds() {
        return catalog.categories().stream().flatMap(c -> c.skus().stream()).map(Catalog.Sku::id);
    }

    private Map<String, Object> valid(String skuId) {
        var categoryId = skuId.substring(0, skuId.indexOf('.'));
        var category = catalog.category(categoryId).orElseThrow();
        var sku = category.skus().stream().filter(s -> s.id().equals(skuId)).findFirst().orElseThrow();
        var selections = new LinkedHashMap<String, List<String>>();
        for (var field : category.fields()) selections.put(field.id(), new ArrayList<>(List.of(
            field.kind().equals("configuration") ? sku.configuration().get(field.id()) : field.options().getFirst().id())));
        var body = new LinkedHashMap<String, Object>();
        body.put("category", category.id()); body.put("catalogVersion", catalog.version()); body.put("skuId", skuId); body.put("selections", selections);
        return body;
    }
    @SuppressWarnings("unchecked")
    private Map<String, List<String>> selections(Map<String, Object> body) { return (Map<String, List<String>>) body.get("selections"); }

    @ParameterizedTest
    @MethodSource("allSkuIds")
    void everySupportedSkuCanPass(String sku) throws Exception {
        http.perform(post("/api/trade/catalog/validate").contentType("application/json").content(json.writeValueAsBytes(valid(sku))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.valid").value(true)).andExpect(jsonPath("$.errors", hasSize(0)));
    }
    @ParameterizedTest @ValueSource(strings={"phone","laptop","pad"})
    void categoryContainsOnlyItsFieldsAndChoices(String category) throws Exception {
        var result = http.perform(get("/api/trade/catalog").param("category",category)).andExpect(status().isOk()).andReturn();
        var tree = json.readTree(result.getResponse().getContentAsByteArray());
        org.junit.jupiter.api.Assertions.assertEquals(catalog.version(), tree.path("version").asText());
        for (var field : tree.path("fields")) {
            org.junit.jupiter.api.Assertions.assertTrue(field.path("id").asText().startsWith(category + "."));
            for (var option : field.path("options")) org.junit.jupiter.api.Assertions.assertTrue(option.path("id").asText().startsWith(category + "."));
        }
    }
    @Test void rejectsCrossCategoryFieldsOptionsAndSku() throws Exception {
        var body = valid("phone.iphone17.8.256");
        body.put("skuId", "laptop.air_m5.16.512");
        selections(body).put("laptop.cpu", List.of("laptop.cpu.m5"));
        selections(body).put("phone.storage", List.of("laptop.disk.512"));
        http.perform(post("/api/trade/catalog/validate").contentType("application/json").content(json.writeValueAsBytes(body)))
            .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.valid").value(false))
            .andExpect(jsonPath("$.errors[*].code", hasItems("INVALID_SKU", "UNKNOWN_FIELD", "INVALID_OPTION")))
            .andExpect(jsonPath("$.errors[?(@.field == 'phone.storage')].allowedValues[0]", not(empty())));

        var padCross = valid("pad.ipad_pro_11_m5.12.256.wifi");
        padCross.put("skuId", "phone.iphone17.8.256");
        selections(padCross).put("phone.ram", List.of("phone.ram.8"));
        selections(padCross).put("pad.storage", List.of("phone.storage.256"));
        http.perform(post("/api/trade/catalog/validate").contentType("application/json").content(json.writeValueAsBytes(padCross)))
            .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.valid").value(false))
            .andExpect(jsonPath("$.errors[*].code", hasItems("INVALID_SKU", "UNKNOWN_FIELD", "INVALID_OPTION")))
            .andExpect(jsonPath("$.errors[?(@.field == 'pad.storage')].allowedValues[0]", not(empty())));
    }
    @Test void rejectsUnsupportedCpuMemoryDiskCombination() throws Exception {
        var body = valid("laptop.air_m5.16.512"); selections(body).put("laptop.ram", List.of("laptop.ram.24"));
        http.perform(post("/api/trade/catalog/validate").contentType("application/json").content(json.writeValueAsBytes(body)))
            .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.errors[*].code", hasItems("INCOMPATIBLE_OPTION","INCOMPATIBLE_CONFIGURATION")));

        var padBody = valid("pad.ipad_pro_11_m5.12.256.wifi"); selections(padBody).put("pad.ram", List.of("pad.ram.16"));
        http.perform(post("/api/trade/catalog/validate").contentType("application/json").content(json.writeValueAsBytes(padBody)))
            .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.errors[*].code", hasItems("INCOMPATIBLE_OPTION","INCOMPATIBLE_CONFIGURATION")));
    }
    @ParameterizedTest @ValueSource(strings={"phone","laptop","pad"})
    void enforcesBothExclusiveGroups(String category) throws Exception {
        var c = catalog.category(category).orElseThrow();
        var body = valid(c.skus().getFirst().id());
        c.exclusiveGroups().forEach(g -> selections(body).put(g.fieldId(), List.of(g.exclusiveOptionId(), g.otherOptionIds().getFirst())));
        http.perform(post("/api/trade/catalog/validate").contentType("application/json").content(json.writeValueAsBytes(body)))
            .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.errors[?(@.code == 'EXCLUSIVE_OPTIONS')]", hasSize(2)));
    }
    @Test void returnsAllMissingFieldsAndPossibleChoices() throws Exception {
        http.perform(post("/api/trade/catalog/validate").contentType("application/json").content("{\"category\":\"phone\",\"catalogVersion\":\""+catalog.version()+"\"}"))
            .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.errors",hasSize(10)))
            .andExpect(jsonPath("$.errors[?(@.field == 'phone.repair')].allowedValues[0]",not(empty())));
        http.perform(post("/api/trade/catalog/validate").contentType("application/json").content("{\"category\":\"pad\",\"catalogVersion\":\""+catalog.version()+"\"}"))
            .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.errors",hasSize(12)))
            .andExpect(jsonPath("$.errors[?(@.field == 'pad.network')].allowedValues[0]",not(empty())));
    }
    @Test void rejectsStaleVersionMultipleSingleChoicesAndDuplicates() throws Exception {
        var body=valid("phone.iphone17.8.256"); body.put("catalogVersion","old");
        selections(body).put("phone.condition",List.of("phone.condition.like_new","phone.condition.like_new"));
        http.perform(post("/api/trade/catalog/validate").contentType("application/json").content(json.writeValueAsBytes(body)))
            .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.errors[*].code",hasItems("VERSION_MISMATCH","SINGLE_SELECT","DUPLICATE_OPTION")));
    }
    @Test void acceptsExplicitUnknownState() throws Exception {
        var body=valid("laptop.air_m5.16.512"); selections(body).put("laptop.keyboard",List.of("laptop.keyboard.unknown"));
        http.perform(post("/api/trade/catalog/validate").contentType("application/json").content(json.writeValueAsBytes(body))).andExpect(status().isOk());
        body=valid("phone.iphone17.8.256"); selections(body).put("phone.repair",List.of("phone.repair.unknown"));
        http.perform(post("/api/trade/catalog/validate").contentType("application/json").content(json.writeValueAsBytes(body))).andExpect(status().isOk());
        body=valid("pad.ipad_pro_11_m5.12.256.wifi"); selections(body).put("pad.repair",List.of("pad.repair.unknown")); selections(body).put("pad.battery",List.of("pad.battery.unknown"));
        http.perform(post("/api/trade/catalog/validate").contentType("application/json").content(json.writeValueAsBytes(body))).andExpect(status().isOk());
    }
    @Test void rejectsUnknownOrMissingCategoryAndMalformedBody() throws Exception {
        http.perform(get("/api/trade/catalog").param("category","tablet")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errors[0].allowedValues", hasSize(3)));
        http.perform(get("/api/trade/catalog")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errors[0].allowedValues[*].id", contains("phone", "laptop", "pad")));
        http.perform(post("/api/trade/catalog/validate").contentType("application/json").content("{broken")).andExpect(status().isBadRequest());
        http.perform(post("/api/trade/catalog/validate").contentType("application/json").content("{\"unexpected\":true}")).andExpect(status().isBadRequest());
        http.perform(post("/api/trade/catalog/validate").contentType("application/json").content("{\"category\":\"tablet\"}"))
            .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.errors[0].field").value("category"))
            .andExpect(jsonPath("$.errors[0].allowedValues[*].id", contains("phone", "laptop", "pad")));
    }
}
