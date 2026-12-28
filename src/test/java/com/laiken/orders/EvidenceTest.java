package com.laiken.orders;

import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class EvidenceTest {
    private Draft.Order order(String evidence) {
        var item = new Draft.Item("香蕉", "散装", BigDecimal.valueOf(2), "斤",null,null,evidence);
        return new Draft.Order("示例",null,null,null,null,"001",List.of(item,item),null);
    }

    @Test void duplicatedLinesAndIdsStayVisible() {
        var order = order("香蕉2斤");
        var flags = Review.validate(new Draft(List.of(order, order), List.of()),new Source("香蕉2斤","",List.of()));
        assertTrue(flags.stream().anyMatch(x -> x.contains("重复下单")));
        assertTrue(flags.stream().anyMatch(x -> x.contains("追加")));
    }
    @Test void outOfRangeImageIsFlagged() {
        var flags = Review.validate(new Draft(List.of(order("图2：香蕉2斤")), List.of()),new Source("","",List.of("test")));
        assertTrue(flags.stream().anyMatch(x -> x.contains("图号")));
    }
    @Test void verifyExcelReferenceAgainstVisibleRows() {
        var src = new Source("","工作表 \"订单\"\n4\tA=\"香蕉\"\n",List.of());
        for (int i = 3;i <= 4;i++) {
            var flags = Review.validate(new Draft(List.of(order("订单 第 " + i + " 行")), List.of()),src);
            assertEquals(i == 3,flags.stream().anyMatch(x -> x.contains("可见工作表行")));
        }
    }
}
