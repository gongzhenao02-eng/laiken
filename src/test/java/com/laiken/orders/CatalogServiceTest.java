package com.laiken.orders;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class CatalogServiceTest {
    private static final String PRODUCT = """
            {"skuId":"0001","name":"苹果","specification":"80 mm","unit":"箱","aliases":["红苹果","红苹果"]}
            """;
    @TempDir Path directory;

    @Test
    void sampleWorkbookKeepsAllOrderAndItemPositions() throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        byte[] workbook = new org.springframework.core.io.ClassPathResource("static/example.xlsx").getContentAsByteArray();
        var source = new Source("", new ExcelReader().read(workbook), List.of());
        Draft draft = new DemoExtractor(json).extract(source);
        var matches = new CatalogService("catalog").match("default", draft);
        assertEquals(2, matches.size());
        assertEquals(2, matches.getFirst().size());
        assertEquals("0001", matches.getFirst().getFirst().skuId());
        assertEquals("AMBIGUOUS", matches.getFirst().getLast().status());
        assertNull(matches.getFirst().getLast().skuId());
        assertEquals("0004", matches.getLast().getFirst().skuId());
    }

    @Test
    void exactNameAndExplicitAliasRequireUnambiguousPackageAndUnit() {
        CatalogService service = new CatalogService("catalog");
        assertEquals("0006", find(service, "default", "农夫", "550 ML x 24", "箱").skuId());
        assertEquals("0004", find(service, "default", "纯牛奶", "250ml*12", "箱").skuId());
        assertEquals("0001", find(service, "default", "苹果", "80mm", "箱").skuId());
        var missingSpec = find(service, "default", "苹果", null, "箱");
        assertEquals("AMBIGUOUS", missingSpec.status());
        assertNull(missingSpec.skuId());
        assertEquals(2, missingSpec.candidates().size());
        assertNull(find(service, "default", "牛奶", "250ml*12", null).skuId());
        assertEquals("UNMATCHED", find(service, "default", "苹果", "80mm", "袋").status());
        assertNull(find(service, "default", "农夫山泉", "550ml", "箱").skuId());
        assertNull(find(service, "default", "农夫山泉", "55 0ml × 12", "箱").skuId());
    }

    @Test
    void fuzzyChineseAndMissingNamesAreNeverPromoted() {
        CatalogService service = new CatalogService("catalog");
        for (String query : List.of("农夫山全", "山泉", "农夫山泉矿泉水")) {
            var result = find(service, "default", query, "550 mL × 12", "箱");
            assertEquals("AMBIGUOUS", result.status());
            assertNull(result.skuId());
            assertEquals(2, result.candidates().size());
        }
        for (String query : new String[]{null, " ", "荔枝", "0004"}) {
            assertEquals("UNMATCHED", find(service, "default", query, null, null).status());
        }
    }

    @Test
    void conflictingAliasesAndDuplicateDescriptionsStayAmbiguous() throws Exception {
        Files.writeString(directory.resolve("1.json"), "[" + PRODUCT + ","
                + PRODUCT.replace("0001", "0002").replace("80", "90").replace("\"苹果\"", "\"富士\"") + "]");
        var match = find(new CatalogService(directory.toString()), "1", "红苹果", "80mm", "箱");
        assertEquals("AMBIGUOUS", match.status());
        assertNull(match.skuId());
        assertEquals(2, match.candidates().size());
        String rows = String.join(",", IntStream.range(0, 7).mapToObj(id -> PRODUCT.replace("0001", "S" + id)).toList());
        Files.writeString(directory.resolve("1.json"), "[" + rows + "]");
        var many = find(new CatalogService(directory.toString()), "1", "苹果", "80mm", "箱");
        assertEquals("AMBIGUOUS", many.status());
        assertNull(many.skuId());
        assertEquals(5, many.candidates().size());
        assertTrue(many.reason().contains("前 5"));
    }

    @Test
    void accountSelectionIsExplicitAndIsolatedUnderConcurrency() throws Exception {
        var service = new CatalogService(directory.toString());
        Files.writeString(directory.resolve("default.json"), "[" + PRODUCT + "]");
        Files.writeString(directory.resolve("123.json"), "[" + PRODUCT.replace("0001", "0009") + "]");
        var calls = IntStream.range(0, 40).mapToObj(i -> CompletableFuture.supplyAsync(() ->
                find(service, i % 2 == 0 ? "123" : "default", "红苹果", "80 mm", "箱").skuId())).toList();
        for (int i = 0; i < calls.size(); i++) {
            assertEquals(i % 2 == 0 ? "0009" : "0001", calls.get(i).get());
        }
        Files.delete(directory.resolve("123.json"));
        var missing = find(service, "123", "苹果", "80 mm", "箱");
        assertEquals("NO_CATALOG", missing.status());
        assertTrue(missing.candidates().isEmpty());
        assertEquals("NO_CATALOG", find(new CatalogService(""), "default", "苹果", "80mm", "箱").status());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "0", "010", "12345678901234567890", "../default", "/tmp/foo", "123.json", "1/../default", "foo", "1 ", "1.0"})
    void rejectsMalformedTenant(String tenant) {
        var e = assertThrows(ApiException.class,
                () -> find(new CatalogService("catalog"), tenant, "苹果", "80mm", "箱"));
        assertEquals("CATALOG_INVALID", e.code);
    }

    @Test
    void rejectsMalformedOrOversizeDataWithoutFallingBack() throws Exception {
        var service = new CatalogService(directory.toString());
        var file = directory.resolve("101.json");
        for (String payload : List.of("[]", "null", "[null]", "[" + PRODUCT + "," + PRODUCT + "]",
                "[" + PRODUCT.replace("\"0001\"", "1") + "]",
                "[" + PRODUCT.replace("\"箱\"", "null") + "]",
                "[" + PRODUCT.replace("\"箱\"", "\"    \"") + "]",
                "[" + PRODUCT.replace("\"箱\"", "\"箱\",\"unit\":\"箱\"") + "]",
                "[" + PRODUCT.replace("aliases", "other") + "]",
                "[" + PRODUCT + "][]", "[" + PRODUCT + "]" + " ".repeat(4 * 1024 * 1024))) {
            Files.writeString(file, payload);
            var e = assertThrows(ApiException.class, () -> find(service, "101", "苹果", "80mm", "箱"));
            assertEquals(503, e.status);
            assertEquals("CATALOG_INVALID", e.code);
            assertFalse(e.getMessage().contains("苹果"));
            assertFalse(e.getMessage().contains(directory.toString()));
        }
    }

    private CatalogService.Match find(CatalogService service, String tenant, String name, String spec, String unit) {
        var item = new Draft.Item(name, spec, BigDecimal.ONE, unit, null, null, "证据");
        var order = new Draft.Order("客户", null, null, null, null, null, List.of(item), null);
        return service.match(tenant, new Draft(List.of(order), List.of())).getFirst().getFirst();
    }
}
