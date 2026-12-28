package com.laiken.orders;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"orders.mode=demo", "orders.service-token="})
@AutoConfigureMockMvc
class RecognitionTest {
    private static final String PATH = "/api/v1/orders/recognize";
    @Autowired MockMvc mvc;

    @Test
    void healthAndReviewPageWorkOffline() throws Exception {
        mvc.perform(get("/health")).andExpect(status().isOk()).andExpect(jsonPath("$.mode").value("demo"))
                .andExpect(jsonPath("$.authRequired").value(false));
        mvc.perform(get("/index.html")).andExpect(status().isOk())
                .andExpect(header().exists("Content-Security-Policy"));
    }

    @Test
    void textKeepsIdentifiersAndDoesNotInventAmounts() throws Exception {
        var res = mvc.perform(post(PATH).contentType("application/json")
                        .content("""
                        {"text":"客户：甲\\n订单号：0004\\n苹果 2.5 斤 4.85\\n牛奶 1 箱"}
                        """))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.requiresReview").value(true))
                .andExpect(jsonPath("$.orders[0].orderNumber").value("0004"))
                .andExpect(jsonPath("$.orders[0].items[0].quantity").value(2.5))
                .andExpect(jsonPath("$.orders[0].items[0].amount").value(nullValue()))
                .andExpect(jsonPath("$.orders[0].items[1].unitPrice").value(nullValue()))
                .andReturn().getResponse();
        assertTrue(res.getContentAsString().contains(res.getHeader("X-Request-Id")));
    }

    @Test
    void sampleWorkbookGroupsCustomersAndKeepsSourceRows() throws Exception {
        var bytes = new ClassPathResource("static/example.xlsx").getContentAsByteArray();
        mvc.perform(multipart(PATH).file("files", new byte[0]))
                .andExpect(status().isBadRequest());
        mvc.perform(multipart(PATH).file(new MockMultipartFile("files","sample.xlsx", null, bytes)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.orders.length()").value(2))
                .andExpect(jsonPath("$.orders[0].items.length()").value(2))
                .andExpect(jsonPath("$.orders[0].items[1].unitPrice").value(4.5))
                .andExpect(jsonPath("$.orders[1].items[0].evidence").value("订单示例 第 4 行"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "{}", "{\"text\":42}", "{\"text\":\"\"}",
            "{\"text\":\"a\",\"text\":\"b\"}", "{\"text\":\"a\",\"model\":\"b\"}", "{}{}"})
    void malformedJsonIsRejected(String body) throws Exception {
        mvc.perform(post(PATH).contentType("application/json").content(body))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.requestId").exists());
    }

    @Test
    void rejectsTruncationAndUnknownFileFields() throws Exception {
        mvc.perform(post(PATH).contentType("application/json").content(" ".repeat(65537)))
                .andExpect(status().isPayloadTooLarge());
        mvc.perform(multipart(PATH).param("text","字".repeat(10001))).andExpect(status().isPayloadTooLarge());
        mvc.perform(multipart(PATH).param("text","苹果 2 箱\n这一行无法解析")).andExpect(status().isUnprocessableEntity());
        mvc.perform(multipart(PATH).file("file",new byte[]{1}).param("text","苹果 2 箱"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void rejectsMixedOrMislabeledFiles() throws Exception {
        var sheet = new MockMultipartFile("files", "sample.xls", null, new byte[]{1});
        var image = new MockMultipartFile("files", "test.png", "image/png", new byte[]{1});
        mvc.perform(multipart(PATH).file(sheet).file(image)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MIXED_FILES"));
        mvc.perform(multipart(PATH).file(image)).andExpect(status().isUnsupportedMediaType());
        mvc.perform(multipart(PATH).file(image).file(image).file(image).file(image).file(image))
                .andExpect(status().isPayloadTooLarge());
    }

    @Test
    void incompleteOrUnsafeSettingsFailClosed() {
        for (String endpoint : new String[]{"", "http://provider.invalid/api", "https://keys@provider.invalid"}) {
            var settings = new OrderSettings("live", "service", endpoint, "model", "secret", 5, 1);
            assertEquals("unconfigured", settings.activeMode());
            assertFalse(settings.toString().contains("secret"));
        }
        assertEquals("unconfigured", new OrderSettings("live","", "https://example.invalid", "a", "b", 1, 1).activeMode());
        assertEquals("unconfigured", new OrderSettings("live","same", "https://example.invalid", "a", "same", 1, 1).activeMode());
    }
}
