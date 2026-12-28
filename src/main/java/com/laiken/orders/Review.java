package com.laiken.orders;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

final class Review {
    private Review() {}

    static List<String> validate(Draft draft, Source source) {
        if (draft == null || draft.orders() == null || draft.warnings() == null
                || draft.orders().size() > 50 || draft.warnings().size() > 100) throw ModelClient.invalid();
        Set<String> flags = new LinkedHashSet<>();
        if (draft.orders().isEmpty()) flags.add("未识别到有效订单，请确认是否为询价、撤单或内容不清。");
        int lines = 0;
        for (int n = 0; n < draft.orders().size(); n++) {
            Draft.Order order = draft.orders().get(n);
            if (order == null || order.items() == null || order.items().isEmpty()) throw ModelClient.invalid();
            lines += order.items().size();
            if (lines > 500) throw ModelClient.invalid();
            String prefix = "订单 " + (n + 1);
            checkStrings(order.customerName(), order.phone(), order.address(), order.deliveryTime(),
                    order.notes(), order.orderNumber());
            checkNumbers(order.totalAmount());
            if (blank(order.customerName())) flags.add(prefix + " 缺少客户名称。");
            if (order.totalAmount() != null && order.totalAmount().signum() < 0) flags.add(prefix + " 总额为负数。");
            BigDecimal sum = BigDecimal.ZERO;
            boolean allAmounts = true;
            for (int j = 0; j < order.items().size(); j++) {
                Draft.Item item = order.items().get(j);
                if (item == null) throw ModelClient.invalid();
                checkStrings(item.name(), item.specification(), item.unit(), item.evidence());
                checkNumbers(item.quantity(), item.unitPrice(), item.amount());
                String line = prefix + " 第 " + (j + 1) + " 项";
                if (blank(item.name())) flags.add(line + " 商品不明确。");
                if (blank(item.unit())) flags.add(line + " 缺少单位。");
                if (item.quantity() == null || item.quantity().signum() <= 0) flags.add(line + " 数量缺失或非正。");
                if ((item.unitPrice() != null && item.unitPrice().signum() < 0)
                        || (item.amount() != null && item.amount().signum() < 0)) flags.add(line + " 存在负金额。");
                if (blank(item.evidence())) flags.add(line + " 缺少原文证据。");
                else if (source.images().isEmpty() && source.sheet().isBlank()
                        && !source.text().contains(item.evidence())) flags.add(line + " 证据与原文不完全一致。");
                if (item.amount() == null) {
                    allAmounts = false;
                } else {
                    sum = sum.add(item.amount());
                    if (item.quantity() != null && item.unitPrice() != null && item.quantity()
                            .multiply(item.unitPrice()).setScale(2, RoundingMode.HALF_UP).compareTo(item.amount()) != 0) {
                        flags.add(line + " 数量 × 单价与金额不符。");
                    }
                }
            }
            if (allAmounts && order.totalAmount() != null && sum.compareTo(order.totalAmount()) != 0) {
                flags.add(prefix + " 明细合计与总额不符，请核对折扣、运费和税费。");
            }
        }
        for (String warning : draft.warnings()) {
            if (blank(warning) || warning.length() > 500) throw ModelClient.invalid();
            flags.add(warning);
        }
        return List.copyOf(flags);
    }

    private static boolean blank(String value) { return value == null || value.isBlank(); }

    private static void checkStrings(String... values) {
        for (String s : values) if (s != null && s.length() > 1000) throw ModelClient.invalid();
    }

    private static void checkNumbers(BigDecimal... values) {
        for (BigDecimal v : values) {
            if (v != null && (v.precision() > 15 || v.scale() < -12 || v.scale() > 6
                    || v.precision() - v.scale() > 12)) throw ModelClient.invalid();
        }
    }
}
