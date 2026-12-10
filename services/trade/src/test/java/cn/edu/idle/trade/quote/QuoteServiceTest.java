package cn.edu.idle.trade.quote;

import cn.edu.idle.common.AiContracts.*;
import cn.edu.idle.trade.catalog.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.StringReader;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class QuoteServiceTest {
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private final CatalogService catalog = new CatalogService(json);
    private final FactsService facts = new FactsService(catalog);
    private static final String HEADER = "sample_version,sample_id,category,sku,condition,defect_group,simulated_deal_date,price_fen\n";
    QuoteServiceTest() throws Exception {}
    private Match match(String sku, String defectGroup) {
        String c = sku.substring(0, sku.indexOf('.'));
        return new Match(catalog.version(), c, sku, c + ".condition.like_new", defectGroup);
    }
    private Match match(String sku) { return match(sku, "NONE"); }
    @Test void fixedPhoneLaptopPadAndInsufficientSampleFixtures() throws Exception {
        var store = new MockPriceStore(json);
        assertEquals(3594, store.snapshot().count());
        var quotes = new QuoteService(store, facts);

        var phone = quotes.quote(match("phone.iphone17.8.256"));
        assertEquals(5, phone.count()); assertEquals(460000L, phone.medianFen()); assertEquals(450000L, phone.q25Fen()); assertEquals(470000L, phone.q75Fen());
        assertEquals("2026-12-06", phone.asOf()); assertEquals("2026.12.06-v1", phone.sampleVersion()); assertEquals("SIMULATED", phone.source());

        var phoneDent = quotes.quote(match("phone.iphone17.8.256", "STRUCTURAL"));
        assertEquals(5, phoneDent.count()); assertEquals(420000L, phoneDent.medianFen()); assertEquals(410000L, phoneDent.q25Fen()); assertEquals(430000L, phoneDent.q75Fen());

        var laptop = quotes.quote(match("laptop.air_m5.16.512"));
        assertEquals(5, laptop.count()); assertEquals(700000L, laptop.medianFen()); assertEquals(680000L, laptop.q25Fen()); assertEquals(720000L, laptop.q75Fen());

        var laptopOther = quotes.quote(match("laptop.air_m5.24.1024"));
        assertEquals(2, laptopOther.count()); assertNull(laptopOther.medianFen()); assertNull(laptopOther.q25Fen()); assertNull(laptopOther.q75Fen());

        var pad = quotes.quote(match("pad.ipad_pro_11_m5.12.256.wifi"));
        assertEquals(5, pad.count()); assertEquals(640000L, pad.medianFen()); assertEquals(630000L, pad.q25Fen()); assertEquals(650000L, pad.q75Fen());

        var padOther = quotes.quote(match("pad.ipad_pro_11_m5.16.1024.cellular"));
        assertEquals(2, padOther.count()); assertNull(padOther.medianFen()); assertNull(padOther.q25Fen()); assertNull(padOther.q75Fen());
    }
    private MockPriceStore emptyStore() { return new MockPriceStore(new MockPriceStore.Metadata("v1", LocalDate.of(2026,12,6), "SIMULATED")); }
    private String row(String id, String date, String price) { return "v1," + id + ",phone,phone.iphone17.8.256,phone.condition.like_new,NONE," + date + "," + price + "\n"; }
    @Test void fourVsFiveDuplicateImportDate89Vs90FutureAndInvalidMoney() throws Exception {
        var store = emptyStore(); var quotes = new QuoteService(store, facts); var match = match("phone.iphone17.8.256");
        String four = HEADER + row("a","2026-12-06","440000") + row("b","2026-11-06","450000")
            + row("c","2026-10-06","460000") + row("d","2026-09-09","470000");
        store.importCsv(new StringReader(four));
        assertEquals(4, quotes.quote(match).count()); assertNull(quotes.quote(match).medianFen());
        String boundaries = HEADER + row("e","2026-09-08","480000") // exactly day 89
            + row("day90","2026-09-07","999999") + row("future","2026-12-07","999999")
            + row("zero","2026-12-06","0") + row("negative","2026-12-06","-1")
            + row("fraction","2026-12-06","1.5") + row("empty","2026-12-06","")
            + row("large","2026-12-06","100000001") + row("overflow","2026-12-06","999999999999999999999999")
            + row("a","2026-12-06","440000");
        store.importCsv(new StringReader(boundaries)); var first = quotes.quote(match);
        assertEquals(5, first.count()); assertEquals(460000L, first.medianFen());
        store.importCsv(new StringReader(four)); store.importCsv(new StringReader(boundaries));
        assertEquals(first, quotes.quote(match));
    }
    @Test void strictMatchingAndVersionsNeverMix() throws Exception {
        var store = emptyStore(); String same = row("a","2026-12-06","440000");
        store.importCsv(new StringReader(HEADER + same + same.replace("v1,", "v2,")
            + row("b","2026-12-06","440000").replace("phone.iphone17.8.256", "phone.iphone17.8.512")
            + row("c","2026-12-06","440000").replace("phone.condition.like_new", "phone.condition.light")
            + row("d","2026-12-06","440000").replace(",NONE,", ",STRUCTURAL,")
            + row("e","2026-12-06","440000").replace(",phone,", ",laptop,")));
        assertEquals(1, new QuoteService(store, facts).quote(match("phone.iphone17.8.256")).count());
        assertEquals(6, store.samples().size());
    }
    @Test void conflictingDuplicateRejectsWholeImport() throws Exception {
        var store = emptyStore(); store.importCsv(new StringReader(HEADER + row("a","2026-12-06","100")));
        assertThrows(IllegalStateException.class, () -> store.importCsv(new StringReader(HEADER + row("b","2026-12-06","200") + row("a","2026-12-06","300"))));
        assertEquals(1, store.samples().size());
    }
    @Test void interpolatesEvenAndNonIntegerPositionsInFen() {
        var values = List.of(100L,101L,102L,103L,104L,105L);
        assertEquals(103, QuoteService.percentile(values,50));
        assertEquals(101, QuoteService.percentile(values,25)); assertEquals(104, QuoteService.percentile(values,75));
        assertEquals(165025, QuoteService.percentile(List.of(160000L,165000L,165100L,180000L,190000L,200000L),25));
    }
    @Test void defectSeverityUsesWorstAndFactsKeepUnknownAndEverySelectedAccessory() {
        var category = catalog.category("phone").orElseThrow(); var sku=category.skus().getFirst();
        var selected = new LinkedHashMap<String,List<String>>();
        category.fields().forEach(f -> selected.put(f.id(), List.of(f.kind().equals("configuration") ? sku.configuration().get(f.id()) : f.options().getFirst().id())));
        selected.put("phone.repair",List.of("phone.repair.unknown"));
        selected.put("phone.accessories",List.of("phone.accessories.cable"));
        selected.put("phone.defects",List.of("phone.defects.screen_scratch","phone.defects.frame_dent"));
        var f=facts.resolve(new SelectionRequest("phone",catalog.version(),sku.id(),selected));
        assertEquals("STRUCTURAL", f.match().defectGroup());
        assertTrue(f.template().description().contains("维修情况：未知"));
        assertTrue(f.template().description().contains("屏幕划痕、边框磕碰")); assertTrue(f.template().description().contains("数据线"));
        selected.put("phone.defects",List.of("phone.defects.frame_dent","phone.defects.camera_fault"));
        assertEquals("FUNCTIONAL", facts.resolve(new SelectionRequest("phone",catalog.version(),sku.id(),selected)).match().defectGroup());

        var pad = catalog.category("pad").orElseThrow(); var padSku = pad.skus().getFirst();
        var padSelected = new LinkedHashMap<String,List<String>>();
        pad.fields().forEach(field -> padSelected.put(field.id(), List.of(field.kind().equals("configuration") ? padSku.configuration().get(field.id()) : field.options().getFirst().id())));
        padSelected.put("pad.repair", List.of("pad.repair.unknown"));
        padSelected.put("pad.accessories", List.of("pad.accessories.stylus"));
        padSelected.put("pad.defects", List.of("pad.defects.screen_scratch", "pad.defects.bright_pixel"));
        var padFacts = facts.resolve(new SelectionRequest("pad", catalog.version(), padSku.id(), padSelected));
        assertEquals("FUNCTIONAL", padFacts.match().defectGroup());
        assertTrue(padFacts.template().description().contains("手写笔"));
    }

    @Test void all60SkusAcrossAllConditionsAndDefectGroupsHaveConsistentMonotonicQuotes() throws Exception {
        var store = new MockPriceStore(json);
        assertEquals(3594, store.snapshot().count());
        var quotes = new QuoteService(store, facts);
        var defectGroups = List.of("NONE", "COSMETIC", "STRUCTURAL", "FUNCTIONAL");
        var expectedLowSampleKeys = Set.of(
            "laptop.air_m5.24.1024|laptop.condition.like_new|NONE",
            "pad.ipad_pro_11_m5.16.1024.cellular|pad.condition.like_new|NONE"
        );
        int totalSkus = 0, totalCombinations = 0, pricedCombinations = 0, lowSampleCombinations = 0;

        for (var category : catalog.categories()) {
            var conditions = List.of(
                category.id() + ".condition.like_new",
                category.id() + ".condition.light",
                category.id() + ".condition.visible"
            );
            for (var sku : category.skus()) {
                totalSkus++;
                var medians = new HashMap<String, Long>();
                for (var condition : conditions) {
                    for (var defectGroup : defectGroups) {
                        totalCombinations++;
                        var key = sku.id() + "|" + condition + "|" + defectGroup;
                        var quote = quotes.quote(new Match(catalog.version(), category.id(), sku.id(), condition, defectGroup));
                        assertEquals("2026-12-06", quote.asOf());
                        assertEquals("2026.12.06-v1", quote.sampleVersion());
                        assertEquals("SIMULATED", quote.source());

                        if (expectedLowSampleKeys.contains(key)) {
                            lowSampleCombinations++;
                            assertEquals(2, quote.count(), "Expected 2 samples for " + key);
                            assertNull(quote.medianFen(), "Expected null medianFen for " + key);
                            assertNull(quote.q25Fen(), "Expected null q25Fen for " + key);
                            assertNull(quote.q75Fen(), "Expected null q75Fen for " + key);
                        } else {
                            pricedCombinations++;
                            assertEquals(5, quote.count(), "Expected 5 samples for " + key);
                            assertNotNull(quote.q25Fen(), "Expected q25Fen for " + key);
                            assertNotNull(quote.medianFen(), "Expected medianFen for " + key);
                            assertNotNull(quote.q75Fen(), "Expected q75Fen for " + key);
                            assertTrue(quote.q25Fen() > 0 && quote.q25Fen() < quote.medianFen() && quote.medianFen() < quote.q75Fen(),
                                "Expected 0 < q25 < median < q75 for " + key + " but got " + quote);
                            medians.put(condition + "|" + defectGroup, quote.medianFen());
                        }
                    }
                }

                // Condition monotonicity: like_new > light > visible for every defect group
                for (var defectGroup : defectGroups) {
                    Long likeNew = medians.get(conditions.get(0) + "|" + defectGroup);
                    Long light = medians.get(conditions.get(1) + "|" + defectGroup);
                    Long visible = medians.get(conditions.get(2) + "|" + defectGroup);
                    assertNotNull(light);
                    assertNotNull(visible);
                    if (likeNew != null) {
                        assertTrue(likeNew > light, "Expected like_new > light for " + sku.id() + " " + defectGroup);
                    }
                    assertTrue(light > visible, "Expected light > visible for " + sku.id() + " " + defectGroup);
                }

                // Defect group monotonicity: NONE > COSMETIC > STRUCTURAL > FUNCTIONAL for every condition
                for (var condition : conditions) {
                    Long none = medians.get(condition + "|NONE");
                    Long cosmetic = medians.get(condition + "|COSMETIC");
                    Long structural = medians.get(condition + "|STRUCTURAL");
                    Long functional = medians.get(condition + "|FUNCTIONAL");
                    assertNotNull(cosmetic);
                    assertNotNull(structural);
                    assertNotNull(functional);
                    if (none != null) {
                        assertTrue(none > cosmetic, "Expected NONE > COSMETIC for " + sku.id() + " " + condition);
                    }
                    assertTrue(cosmetic > structural, "Expected COSMETIC > STRUCTURAL for " + sku.id() + " " + condition);
                    assertTrue(structural > functional, "Expected STRUCTURAL > FUNCTIONAL for " + sku.id() + " " + condition);
                }
            }
        }

        assertEquals(60, totalSkus);
        assertEquals(720, totalCombinations);
        assertEquals(718, pricedCombinations);
        assertEquals(2, lowSampleCombinations);
    }

    @Test void priceFactorsComputeBaselineConditionAndDefectLaddersAccurately() throws Exception {
        var store = new MockPriceStore(json);
        var quotes = new QuoteService(store, facts);

        var target = new Match(catalog.version(), "phone", "phone.iphone17.8.256", "phone.condition.light", "STRUCTURAL");
        var pf = quotes.factors(target);
        assertEquals("phone.condition.like_new", pf.baseline().condition());
        assertEquals("NONE", pf.baseline().defectGroup());
        assertEquals(460000L, pf.baselineMedianFen());

        assertEquals(3, pf.conditionLadder().size());
        assertEquals("phone.condition.like_new", pf.conditionLadder().get(0).key());
        assertEquals("phone.condition.light", pf.conditionLadder().get(1).key());
        assertEquals("phone.condition.visible", pf.conditionLadder().get(2).key());
        assertEquals(0L, pf.conditionLadder().get(1).deltaFen());
        assertTrue(pf.conditionLadder().get(0).deltaFen() > 0);
        assertTrue(pf.conditionLadder().get(2).deltaFen() < 0);

        assertEquals(4, pf.defectLadder().size());
        assertEquals("NONE", pf.defectLadder().get(0).key());
        assertEquals(0L, pf.defectLadder().get(0).deltaFen());
        assertTrue(pf.defectLadder().get(1).deltaFen() < 0);
        assertTrue(pf.defectLadder().get(2).deltaFen() < pf.defectLadder().get(1).deltaFen());
        assertTrue(pf.defectLadder().get(3).deltaFen() < pf.defectLadder().get(2).deltaFen());

        // Low-sample baseline SKU handles null baseline median cleanly
        var lowSample = quotes.factors(match("laptop.air_m5.24.1024", "NONE"));
        assertNull(lowSample.baselineMedianFen());
        assertEquals(2, lowSample.conditionLadder().get(0).count());
        assertNull(lowSample.conditionLadder().get(0).medianFen());
        assertNotNull(lowSample.conditionLadder().get(1).medianFen());
    }
}
