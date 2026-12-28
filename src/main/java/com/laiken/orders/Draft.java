package com.laiken.orders;

import java.math.BigDecimal;
import java.util.List;

/** The model can supply extraction fields only. Server-owned review flags are added separately. */
record Draft(List<Order> orders, List<String> warnings) {
    record Order(String customerName, String phone, String address, String deliveryTime,
                 String notes, String orderNumber, List<Item> items, BigDecimal totalAmount) {}

    record Item(String name, String specification, BigDecimal quantity, String unit,
                BigDecimal unitPrice, BigDecimal amount, String evidence) {}
}
