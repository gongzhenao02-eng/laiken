package com.laiken.orders;

import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.type.LogicalType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;

/** Only the authenticated server context selects the catalog. No SKU or tenant comes from the model. */
@Component
class CatalogService {
    record Candidate(String skuId, String name, String specification, String unit) {}
    record Match(String status, String skuId, List<Candidate> candidates, String reason) {}
    private record Row(String skuId, String name, String specification, String unit, List<String> aliases) {}

    private static final Pattern TENANT = Pattern.compile("default|[1-9][0-9]{0,18}");
    private static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final int MAX_PRODUCTS = 10_000;
    private static final int MAX_ALIASES = 6;
    private static final int MAX_FIELD = 96;
    private static final int MAX_DEPTH = 4;
    private static final Match NO_CATALOG = new Match("NO_CATALOG", null, List.of(), "本账套尚未配置商品目录。");
    private final String directory;
    private final ObjectMapper reader;

    CatalogService(@Value("${ORDER_CATALOG_DIR:}") String directory) {
        this.directory = directory;
        reader = JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
        reader.getFactory().setStreamReadConstraints(StreamReadConstraints.builder()
                .maxNestingDepth(MAX_DEPTH).maxStringLength(MAX_FIELD).build());
        for (var shape : List.of(CoercionInputShape.Integer, CoercionInputShape.Float, CoercionInputShape.Boolean)) {
            reader.coercionConfigFor(LogicalType.Textual).setCoercion(shape, CoercionAction.Fail);
        }
    }

    List<List<Match>> match(String tenant, Draft draft) {
        CatalogIndex index = load(tenant);
        return draft.orders().stream().map(order -> order.items().stream()
                .map(item -> index == null ? NO_CATALOG : index.find(item)).toList()).toList();
    }

    // Snapshot once for the entire draft. No cross-request tenant cache or fallback to another file.
    private CatalogIndex load(String tenant) {
        if (tenant == null || !TENANT.matcher(tenant).matches()) {
            throw invalid();
        }
        if (directory.isBlank()) {
            return null;
        }
        try {
            Path root = Path.of(directory);
            if (!Files.isDirectory(root)) {
                throw invalid();
            }
            Path file = root.resolve(tenant + ".json");
            if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) {
                return null;
            }
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                throw invalid();
            }
            try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                byte[] data = input.readNBytes(MAX_BYTES + 1);
                if (data.length > MAX_BYTES) {
                    throw invalid();
                }
                return index(reader.readValue(data, Row[].class));
            }
        } catch (IOException | IllegalArgumentException | SecurityException ex) {
            // Parser errors can contain catalog content or paths. Expose only the failure category.
            throw invalid();
        }
    }

    private CatalogIndex index(Row[] rows) {
        if (rows == null || rows.length == 0 || rows.length > MAX_PRODUCTS) {
            throw invalid();
        }
        var ids = new HashSet<String>();
        CatalogIndex result = new CatalogIndex();
        for (Row row : rows) {
            if (row == null || !valid(row.skuId()) || !ids.add(row.skuId()) || !valid(row.name())
                    || !valid(row.specification()) || !valid(row.unit())) {
                throw invalid();
            }
            List<String> aliases = row.aliases() == null ? List.of() : row.aliases();
            if (aliases.size() > MAX_ALIASES || !aliases.stream().allMatch(CatalogService::valid)) {
                throw invalid();
            }
            result.add(new Candidate(row.skuId(), row.name(), row.specification(), row.unit()), aliases);
        }
        return result;
    }

    private static boolean valid(String value) {
        return value != null && !value.isBlank() && value.length() <= MAX_FIELD && value.equals(value.strip())
                && value.codePoints().noneMatch(ch -> Character.isISOControl(ch) || Character.getType(ch) == Character.FORMAT);
    }

    private static ApiException invalid() {
        return new ApiException(503, "CATALOG_INVALID", "商品目录无法加载，请联系管理员检查账套和目录配置。");
    }
}
