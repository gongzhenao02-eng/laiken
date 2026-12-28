package com.laiken.orders;

import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Pattern;

/** Restricted offline vocabulary. A failed clause rejects the entire draft instead of omitting it. */
final class ShortOrderParser {
    private static final String UNITS = "(箱|件|斤|公斤|千克|包|瓶|袋|盒|罐|个|提|桶|板|筐|支|根|份|听|打|杯|套)";
    private static final String AMOUNT = "([0-9]{1,8}(?:[.][0-9]{1,4})?|[一二两三四五六七八九十]{1,3})";
    private static final String PRODUCT = "([\\p{IsHan}A-Za-z]{1,36}?)";
    private static final String SPEC = "([0-9]{1,6}(?:[.][0-9]{1,3})?\\s*(?:ml|kg|g|l|mm|克|毫升|升)"
            + "(?:\\s*[×x*]\\s*[0-9]{1,4})?)?";
    private static final Pattern ITEM = Pattern.compile("^(?:请|麻烦)?(?:帮我|给我)?(?:再加|再来|发|送|要|来)?"
            + PRODUCT + "\\s*" + SPEC + "\\s*(改成|改为|加订|再加|来|要|订|×)?\\s*"
            + AMOUNT + "\\s*" + UNITS + "$", Pattern.CASE_INSENSITIVE);
    private static final Pattern REVERSED = Pattern.compile("^(?:请|麻烦)?(?:帮我|给我)?(?:再加|再来|发|送|要|来)?"
            + AMOUNT + "\\s*" + UNITS + "\\s*" + PRODUCT + "\\s*" + SPEC + "$", Pattern.CASE_INSENSITIVE);
    private static final Pattern CANCEL = Pattern.compile("^" + PRODUCT + "(?:取消|不要了|取消了)$");
    private static final Pattern TIME = Pattern.compile("^((?:今天|明天|后天)(?:早上|上午|中午|下午|晚上)?)(?:配送|送货|送达|送)$");
    private static final Pattern UNCLEAR = Pattern.compile("不|没|别|库存|报价|询价|上次|之前|原来|退|赠|有货|缺货|大概|大约|还是|或者|取消|改|再加|加订|多少|剩|一共|总计|合计|[和及各或也共]$");
    private static final Pattern HEADER = Pattern.compile("^(客户|地址|电话|送货时间|备注|订单号)[:：]\\s*(.+)$");

    private ShortOrderParser() {}

    static Draft parse(String input) {
        Map<String,String> fields = new HashMap<>();
        Map<String,Draft.Item> lines = new LinkedHashMap<>();
        List<String> flags = new ArrayList<>();
        flags.add("本地短句规则提取，未调用 AI。请逐行核对更改和取消。");
        for (String raw : input.split("\\R")) {
            if (raw.isBlank()) continue;
            var field = HEADER.matcher(raw.strip());
            if (field.matches()) {
                if (field.group(2).length() > 1000 || fields.put(field.group(1), field.group(2)) != null) throw invalid();
                continue;
            }
            for (String part : raw.split("[，,。；;、]")) {
                String phrase = part.strip();
                if (phrase.isEmpty()) continue;
                if (phrase.length() > 128) throw invalid();
                accept(phrase, lines, fields, flags);
                if (lines.size() > 500 || flags.size() > 80) throw invalid();
            }
        }
        if (lines.isEmpty()) throw invalid();
        var order = new Draft.Order(fields.get("客户"),fields.get("电话"),fields.get("地址"),
                fields.get("送货时间"),fields.get("备注"),fields.get("订单号"),List.copyOf(lines.values()),null);
        return new Draft(List.of(order), List.copyOf(flags));
    }

    private static void accept(String phrase, Map<String,Draft.Item> lines, Map<String,String> fields, List<String> flags) {
        var time = TIME.matcher(phrase);
        if (time.matches()) {
            if (fields.put("送货时间", time.group(1)) != null) throw invalid();
            return;
        }
        var cancel = CANCEL.matcher(phrase);
        if (cancel.matches()) {
            if (lines.remove(cancel.group(1)) == null) throw invalid();
            flags.add("按原文移除「" + phrase + "」。");
            return;
        }
        var normal = ITEM.matcher(phrase);
        var reversed = REVERSED.matcher(phrase);
        boolean direct = normal.matches();
        if (!direct && !reversed.matches()) throw invalid();
        String name = direct ? normal.group(1) : reversed.group(3);
        String spec = direct ? normal.group(2) : reversed.group(4);
        String action = direct ? normal.group(3) : null;
        String unit = direct ? normal.group(5) : reversed.group(2);
        BigDecimal qty = quantity(direct ? normal.group(4) : reversed.group(1));
        if (UNCLEAR.matcher(name).find() || "再加".equals(action) || "加订".equals(action)) throw invalid();
        Draft.Item prior = lines.get(name);
        if (action != null && action.startsWith("改")) {
            if (prior == null || !unit.equals(prior.unit()) ||
                    (spec != null && !spec.equalsIgnoreCase(prior.specification()))) throw invalid();
            spec = prior.specification();
            flags.add("已按「" + phrase + "」更正，请对照原文「" + prior.evidence() + "」。");
        } else if (prior != null) {
            throw invalid();
        }
        lines.put(name,new Draft.Item(name,spec,qty,unit,null,null,phrase));
    }

    private static BigDecimal quantity(String value) {
        if (Character.isDigit(value.charAt(0))) return new BigDecimal(value);
        String digits = "零一二三四五六七八九";
        String text = value.replace('两','二');
        if (text.length() == 1 && !text.equals("十")) return BigDecimal.valueOf(digits.indexOf(text));
        if (!text.matches("[一二三四五六七八九]?十[一二三四五六七八九]?")) throw invalid();
        int tens = text.startsWith("十") ? 1 : digits.indexOf(text.charAt(0));
        int ones = text.endsWith("十") ? 0 : digits.indexOf(text.charAt(text.length()-1));
        return BigDecimal.valueOf(10L * tens + ones);
    }

    private static ApiException invalid() {
        return new ApiException(422, "DEMO_FORMAT", "本地规则无法可靠拆分，请每行按“商品 数量 单位 [单价]”填写，或使用已获授权的在线模型。");
    }
}
