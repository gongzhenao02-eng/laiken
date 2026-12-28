package com.laiken.orders;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import com.fasterxml.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;

class ShortOrderTest {
    private Draft parse(String text) {
        return new DemoExtractor(new ObjectMapper()).extract(new Source(text, "", List.of()));
    }

    @Test
    void interpretsOnlyExplicitCorrectionsAndCancellations() {
        String text = "客户：星谷超市\n农夫山泉550ml来20箱，可口可乐无糖10件，再加5箱雪碧，雪碧不要了，农夫山泉改成30箱，明天下午送";
        var draft = parse(text);
        var order = draft.orders().getFirst();
        assertEquals(2,order.items().size());
        assertEquals("星谷超市",order.customerName());
        assertEquals("明天下午",order.deliveryTime());
        assertEquals("农夫山泉",order.items().getFirst().name());
        assertEquals("550ml",order.items().getFirst().specification());
        assertEquals(30,order.items().getFirst().quantity().intValueExact());
        assertEquals("可口可乐无糖",order.items().getLast().name());
        assertTrue(draft.warnings().stream().anyMatch(s -> s.contains("雪碧")));
    }

    @Test
    void recognizesUnitsAndKeepsPackSizesSeparate() {
        var items = parse("来两箱牛奶，苹果十二斤，农夫山泉550ml×24来5箱").orders().getFirst().items();
        assertEquals(2,items.getFirst().quantity().intValueExact());
        assertEquals("牛奶",items.getFirst().name());
        assertEquals(12,items.get(1).quantity().intValueExact());
        assertEquals("550ml×24",items.getLast().specification());
        assertEquals(5,items.getLast().quantity().intValueExact());
    }

    @ParameterizedTest
    @ValueSource(strings={"香蕉2斤，苹果改成三箱","牛奶来两箱，牛奶改成三瓶","苹果2箱，牛奶多少钱",
            "苹果2箱，苹果3箱","不要苹果20箱","苹果20箱，苹果不要了","库存牛奶2箱","苹果2箱，水改成30箱"})
    void refusesUnsafeOrAmbiguousOrders(String input) {
        assertEquals("DEMO_FORMAT",assertThrows(ApiException.class, () -> parse(input)).code);
    }
}
