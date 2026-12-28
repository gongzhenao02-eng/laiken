package com.laiken.orders;

import com.laiken.orders.CatalogService.Candidate;
import com.laiken.orders.CatalogService.Match;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Conservative, request-scoped name index. Approximate names can only produce review suggestions. */
final class CatalogIndex {
    private static final int SHOWN = 5;
    private static final int MIN_CONTAINS = 2;
    private static final int MIN_TYPO = 3;
    private static final Pattern SPACE = Pattern.compile("[\\p{Z}\\s]+");
    private static final Pattern METRIC = Pattern.compile("(?<=\\d) (?=(?:ml|mg|mm|cm|kg|g|l)(?:$|[ ×x*]))");
    private static final Pattern TIMES = Pattern.compile("(?<=[a-z0-9瓶听罐袋盒]) ?[×x*] ?(?=\\d)");
    private final Map<String, List<Product>> byName = new LinkedHashMap<>();

    private record Product(Candidate row, String name, String spec, String unit) {}

    void add(Candidate row, List<String> aliases) {
        var product = new Product(row, key(row.name()), specification(row.specification()), key(row.unit()));
        Set<String> names = new LinkedHashSet<>();
        names.add(product.name());
        aliases.forEach(alias -> names.add(key(alias)));
        for (String name : names) {
            byName.computeIfAbsent(name, ignored -> new ArrayList<>()).add(product);
        }
    }

    Match find(Draft.Item item) {
        String name = key(item.name());
        String spec = specification(item.specification());
        String unit = key(item.unit());
        if (name.isEmpty()) {
            return new Match("UNMATCHED", null, List.of(), "缺少商品名称。");
        }
        List<Product> exact = byName.get(name);
        if (exact == null) {
            return suggest(name);
        }
        List<Product> compatible = exact.stream()
                .filter(row -> spec.isEmpty() || row.spec().equals(spec))
                .filter(row -> unit.isEmpty() || row.unit().equals(unit)).toList();
        if (compatible.isEmpty()) {
            return review("UNMATCHED", exact, "名称已找到，但规格或单位不一致，请核对包装。");
        }
        if (spec.isEmpty() || unit.isEmpty()) {
            return review("AMBIGUOUS", compatible, "缺少规格或单位，请对照原件。");
        }
        if (exact.stream().anyMatch(row -> !row.name().equals(exact.getFirst().name()))) {
            return review("AMBIGUOUS", exact, "此名称对应多种商品，请核实别名。");
        }
        if (compatible.size() != 1) {
            return review("AMBIGUOUS", compatible, "同名同规格同单位仍有多个编码，请人工选择。");
        }
        Candidate found = compatible.getFirst().row();
        return new Match("MATCHED", found.skuId(), List.of(found), "名称或别名、规格、单位唯一对应，仍需核对原件。");
    }

    private Match suggest(String name) {
        Set<Candidate> rows = new LinkedHashSet<>();
        for (var entry : byName.entrySet()) {
            if (!similar(name, entry.getKey())) {
                continue;
            }
            for (Product product : entry.getValue()) {
                rows.add(product.row());
                if (rows.size() > SHOWN) {
                    break;
                }
            }
            if (rows.size() > SHOWN) {
                break;
            }
        }
        if (rows.isEmpty()) {
            return new Match("UNMATCHED", null, List.of(), "未找到对应商品。");
        }
        return new Match("AMBIGUOUS", null, rows.stream().limit(SHOWN).toList(),
                "仅名称相似，候选需人工核实。" + limitNotice(rows.size()));
    }

    private static boolean similar(String name, String other) {
        int shorter = Math.min(name.length(), other.length());
        if (shorter >= MIN_CONTAINS && (name.contains(other) || other.contains(name))) {
            return true;
        }
        if (shorter < MIN_TYPO || name.length() != other.length()) {
            return false;
        }
        // One different character, e.g. 农夫山全 / 农夫山泉.
        int mismatches = 0;
        for (int i = 0; i < shorter; i++) {
            if (name.charAt(i) != other.charAt(i) && ++mismatches > 1) {
                return false;
            }
        }
        return true;
    }

    private static Match review(String status, List<Product> rows, String reason) {
        return new Match(status, null, rows.stream().limit(SHOWN).map(Product::row).toList(),
                reason + limitNotice(rows.size()));
    }

    private static String limitNotice(int size) {
        return size > SHOWN ? "仅列前 " + SHOWN + " 项。" : "";
    }

    private static String key(String text) {
        return text == null ? "" : SPACE.matcher(text).replaceAll(" ").strip().toLowerCase(Locale.ROOT);
    }

    private static String specification(String text) {
        String compact = METRIC.matcher(key(text)).replaceAll("");
        return TIMES.matcher(compact).replaceAll("×");
    }
}
