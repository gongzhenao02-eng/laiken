package com.laiken.orders;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"orders.mode=live", "orders.service-token=local-test-token",
        "orders.api-key=provider-test-token", "orders.model=test-vision", "orders.timeout-seconds=2"})
@AutoConfigureMockMvc
class ModelIntegrationTest {
    private static final String PATH = "/api/v1/orders/recognize";
    private static final String TOKEN = "Bearer local-test-token";
    private static final String OUTPUT = """
        {"orders":[{"customerName":"甲","items":[{"name":"苹果","quantity":2,"unit":"箱",
        "unitPrice":10.5,"amount":22,"evidence":"苹果 2 箱"}],"totalAmount":21},
        {"customerName":"乙","items":[{"name":"香蕉","quantity":null,"unit":"斤"}]}],"warnings":["截图重叠"]}
        """;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final AtomicReference<JsonNode> sent = new AtomicReference<>();
    private static final AtomicReference<String> auth = new AtomicReference<>();
    private static HttpServer stub;
    private static volatile int statusCode;
    private static volatile String reply;
    private static volatile boolean slow;
    @Autowired MockMvc mvc;

    @DynamicPropertySource
    static void start(DynamicPropertyRegistry properties) throws IOException {
        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        stub.createContext("/v1/chat/completions", exchange -> {
            try (exchange) {
                auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
                sent.set(JSON.readTree(exchange.getRequestBody()));
                if (slow) {
                    try { Thread.sleep(3200); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    return;
                }
                byte[] body = reply.getBytes(UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(statusCode, 0);
                exchange.getResponseBody().write(body);
            }
        });
        stub.start();
        properties.add("orders.endpoint", () -> "http://127.0.0.1:" + stub.getAddress().getPort() + "/v1/chat/completions");
    }

    @AfterAll
    static void shutdown() { stub.stop(0); }

    @BeforeEach
    void reset() throws Exception {
        sent.set(null);
        slow = false;
        statusCode = 200;
        reply = envelope(OUTPUT, "stop");
    }

    private String envelope(String content, String reason) throws IOException {
        return JSON.writeValueAsString(Map.of("choices", List.of(Map.of(
                "finish_reason", reason, "message", Map.of("content", content)))));
    }

    @Test
    void authBeforeModel() throws Exception {
        mvc.perform(post(PATH).contentType("application/json").content("{}")).andExpect(status().isUnauthorized());
        mvc.perform(post(PATH).header("Authorization","Bearer provider-test-token")
                .contentType("application/json").content("{}")).andExpect(status().isUnauthorized());
        assertNull(sent.get());
        mvc.perform(get("/health")).andExpect(jsonPath("$.authRequired").value(true))
                .andExpect(content().string(not(containsString("token"))));
    }

    @Test
    void multipartSendsActualImageDataInOrderAndFlagsArithmetic() throws Exception {
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(24, 16, BufferedImage.TYPE_INT_RGB), "png", bytes);
        var png = new MockMultipartFile("files", "private-name.png", "image/png", bytes.toByteArray());
        bytes.reset();
        ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "jpg", bytes);
        var jpg = new MockMultipartFile("files", "b.jpg", "image/jpeg", bytes.toByteArray());
        mvc.perform(multipart(PATH).file(png).file(jpg).param("text","以最后一条为准").header("Authorization",TOKEN))
                .andExpect(status().isOk()).andExpect(jsonPath("$.requiresReview").value(true))
                .andExpect(jsonPath("$.mode").value("live")).andExpect(jsonPath("$.orders.length()").value(2))
                .andExpect(jsonPath("$.warnings", hasItems(containsString("数量 × 单价"), containsString("总额不符"),
                        containsString("数量缺失"), containsString("截图重叠"))));
        assertEquals("Bearer provider-test-token", auth.get());
        assertFalse(sent.get().toString().contains("private-name"));
        assertEquals("test-vision", sent.get().get("model").asText());
        JsonNode parts = sent.get().at("/messages/1/content");
        assertTrue(parts.at("/0/text").asText().contains("以最后一条为准"));
        assertTrue(parts.at("/1/image_url/url").asText().startsWith("data:image/png;base64,"));
        assertTrue(parts.at("/2/image_url/url").asText().startsWith("data:image/jpeg;base64,"));
    }

    @Test
    void spreadsheetTransmitsOnlyExtractedContent() throws Exception {
        byte[] bytes = new ClassPathResource("static/example.xlsx").getContentAsByteArray();
        var file = new MockMultipartFile("files","test.xlsx", null, bytes);
        mvc.perform(multipart(PATH).file(file).header("Authorization", TOKEN)).andExpect(status().isOk());
        assertTrue(sent.get().at("/messages/1/content/0/text").asText().contains("示例门店乙"));
        assertFalse(sent.get().toString().contains("base64"));
    }

    @Test
    void nonOrderIsNotAnInventedDraft() throws Exception {
        reply = envelope("{\"orders\":[],\"warnings\":[\"仅询价\"]}", "stop");
        mvc.perform(input()).andExpect(status().isOk()).andExpect(jsonPath("$.orders").isEmpty())
                .andExpect(jsonPath("$.warnings", hasItem("仅询价")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"not json", "null", "{\"orders\":[null],\"warnings\":[]}",
            "{\"orders\":[],\"warnings\":[],\"requiresReview\":false}",
            "{\"orders\":[{\"items\":[{\"quantity\":\"三箱\"}]}],\"warnings\":[]}",
            "{\"orders\":[{\"items\":[{\"quantity\":1e100}]}],\"warnings\":[]}"})
    void invalidResultsFailClosed(String output) throws Exception {
        reply = envelope(output, "stop");
        mvc.perform(input()).andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("INVALID_MODEL_OUTPUT"));
    }

    @Test
    void rejectsTruncationAndLimitsChunkedBody() throws Exception {
        reply = envelope(OUTPUT, "length");
        mvc.perform(input()).andExpect(status().isBadGateway());
        reply = "x".repeat(1_048_577);
        mvc.perform(input()).andExpect(status().isBadGateway());
    }

    @Test
    void doesNotLeakUpstreamErrorsOrFallBackToDemo() throws Exception {
        statusCode = 429;
        reply = "provider-test-token internal info";
        mvc.perform(input()).andExpect(status().isServiceUnavailable())
                .andExpect(content().string(not(containsString("provider-test-token"))));
        statusCode = 401;
        mvc.perform(input()).andExpect(status().isBadGateway())
                .andExpect(content().string(not(containsString("internal info"))));
    }

    @Test
    void timeoutReturnsGatewayTimeout() throws Exception {
        slow = true;
        mvc.perform(input()).andExpect(status().isGatewayTimeout()).andExpect(jsonPath("$.code").value("MODEL_TIMEOUT"));
    }

    private org.springframework.test.web.servlet.RequestBuilder input() {
        return post(PATH).contentType("application/json").content("{\"text\":\"苹果 2 箱\"}")
                .header("Authorization", TOKEN);
    }
}
