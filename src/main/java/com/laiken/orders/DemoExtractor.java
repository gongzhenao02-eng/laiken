package com.laiken.orders;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Pattern;

/** Offline, deliberately narrow grammar. Never used as a fallback for a failed model request. */
@Component
class DemoExtractor {
    private static final Pattern HEADER = Pattern.compile("^(客户|地址|电话|送货时间|备注|订单号)[:：]\\s*(.+)$");
    private static final Pattern NUMBER = Pattern.compile("[0-9]{1,10}(?:\\.[0-9]{1,4})?");
    private final ObjectMapper json;

    DemoExtractor(ObjectMapper json) {
        this.json = json;
    }

    Draft extract(Source source) {
        if (!source.images().isEmpty()) {
            throw new ApiException(422, "VISION_REQUIRED", "手写单和微信截图需要启用多模态模型。");
        }
        if (!source.sheet().isEmpty() && !source.text().isEmpty()) {
            throw bad("演示模式请单独上传表格，图文或表格加文字需启用模型。");
        }
        List<Draft.Order> orders;
        if (source.sheet().isEmpty()) {
            try {
                orders = text(source.text());
            } catch (ApiException unsupportedFormat) {
                return ShortOrderParser.parse(source.text());
            }
        } else {
            orders = sheet(source.sheet());
        }
        int count = orders.stream().mapToInt(order -> order.items().size()).sum();
        if (orders.size() > 50 || count > 500) throw bad("请分批提交，每次最多 50 单、合计 500 项。");
        return new Draft(orders, List.of("本地演示使用固定格式解析，未调用 AI。"));
    }

    private List<Draft.Order> text(String input) {
        Map<String, String> fields = new HashMap<>();
        List<Draft.Item> items = new ArrayList<>();
        int number = 0;
        for (String raw : input.split("\\R")) {
            number++;
            String line = raw.strip();
            if (line.isBlank()) continue;
            var match = HEADER.matcher(line);
            if (match.matches()) {
                if (fields.put(match.group(1), limited(match.group(2))) != null) {
                    throw bad("重复的订单字段，演示模式每段文字只支持一张订单。");
                }
                continue;
            }
            String[] words = line.split("[\\s　]+");
            if (words.length < 3 || words.length > 4) {
                throw bad("第 " + number + " 行格式不符。演示模式每行按“商品 数量 单位 [单价]”填写。");
            }
            items.add(item(words[0], null, words[1], words[2], words.length == 4 ? words[3] : null, line));
        }
        if (items.isEmpty()) throw bad("请至少填写一行商品。");
        return List.of(new Draft.Order(fields.get("客户"), fields.get("电话"), fields.get("地址"),
                fields.get("送货时间"), fields.get("备注"), fields.get("订单号"), items, null));
    }

    private List<Draft.Order> sheet(String data) {
        List<Draft.Order> orders = new ArrayList<>();
        Map<String, String> columns = new HashMap<>();
        Map<String, List<Draft.Item>> customers = new LinkedHashMap<>();
        String name = "";
        for (String raw : data.split("\n")) {
            if (raw.startsWith("工作表 ")) {
                flush(orders, customers);
                columns.clear();
                name = unquote(raw.substring(4));
                continue;
            }
            String[] row = raw.split("\t");
            Map<String, String> cells = new LinkedHashMap<>();
            for (int i = 1; i < row.length; i++) {
                int eq = row[i].indexOf('=');
                cells.put(row[i].substring(0, eq), unquote(row[i].substring(eq + 1)).strip());
            }
            if (columns.isEmpty()) {
                cells.forEach((col, title) -> {
                    if (!Set.of("客户","商品","规格","数量","单位","单价").contains(title)
                            || columns.put(title, col) != null) throw bad("演示表格仅支持客户、商品、规格、数量、单位、单价，表头不可重复。");
                });
                if (!columns.keySet().containsAll(Set.of("商品","数量","单位"))) {
                    throw bad("演示表格首行需要“商品”“数量”“单位”三列。");
                }
                continue;
            }
            String evidence = name + " 第 " + row[0] + " 行";
            String customer = limited(cells.get(columns.get("客户")));
            if (!columns.values().containsAll(cells.keySet()) || (columns.containsKey("客户") && customer == null)) {
                throw bad("请检查表头和客户字段，每行应填写对应客户。");
            }
            customers.computeIfAbsent(customer, k -> new ArrayList<>()).add(item(
                    cells.get(columns.get("商品")), cells.get(columns.get("规格")),
                    cells.get(columns.get("数量")), cells.get(columns.get("单位")),
                    cells.get(columns.get("单价")), evidence));
        }
        flush(orders, customers);
        if (orders.isEmpty()) throw bad("表格中没有商品行。");
        return orders;
    }

    private void flush(List<Draft.Order> orders, Map<String, List<Draft.Item>> customers) {
        customers.forEach((customer, items) -> orders.add(
                new Draft.Order(customer, null, null, null, null, null, items, null)));
        customers.clear();
    }

    private Draft.Item item(String name, String spec, String quantity, String unit, String price, String evidence) {
        if (name == null || unit == null || quantity == null || !NUMBER.matcher(quantity).matches()
                || (price != null && !NUMBER.matcher(price).matches())) {
            throw bad("请检查商品、数量、单位和单价，演示模式仅支持非负数字，最多 10 位整数和 4 位小数。");
        }
        return new Draft.Item(limited(name), limited(spec), new BigDecimal(quantity), limited(unit),
                price == null ? null : new BigDecimal(price), null, limited(evidence));
    }

    private String unquote(String value) {
        try {
            return json.readValue(value, String.class);
        } catch (JsonProcessingException e) {
            throw bad("表格内容无法解析。");
        }
    }

    private String limited(String value) {
        if (value != null && value.length() > 1000) throw bad("单个字段或商品行不能超过 1000 字符。");
        return value;
    }

    private ApiException bad(String message) {
        return new ApiException(422, "DEMO_FORMAT", message);
    }
}
