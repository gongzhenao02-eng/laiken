package com.laiken.orders;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "orders.mode=demo", "orders.service-token=browser-test", "server.address=127.0.0.1"})
class JobApiTest {
    private static final String BRIDGE = "bridge-test-only-xxxxxxxxxxxxxxxxxxxxxx";
    private static final String BASIC = "{\"text\":\"苹果 2 箱\"}";
    private static final String JOBS = "/api/v1/jobs";
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    @TempDir static Path work;
    @LocalServerPort int port;
    @Autowired ObjectMapper json;

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry registry) throws Exception {
        Files.copy(Path.of("catalog/default.json"), work.resolve("7.json"));
        registry.add("ORDER_BRIDGE_TOKEN", () -> BRIDGE);
        registry.add("ORDER_JOB_DIR", () -> work.toString());
        registry.add("ORDER_CATALOG_DIR", () -> work.toString());
    }

    private HttpRequest request(String verb, String path, String token, String tenant, String operator,
                                String key, String data) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/json").header("Authorization", "Bearer " + token)
                .header("X-Profile-Id", tenant).header("X-Operator-Id", operator)
                .header("Idempotency-Key", key)
                .method(verb, HttpRequest.BodyPublishers.ofString(data)).build();
    }

    private JsonNode call(int status, HttpRequest request) throws Exception {
        var response = HTTP.send(request, HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(status, response.statusCode());
        return json.readTree(response.body());
    }

    private HttpRequest submit(String key, String text) {
        return request("POST", JOBS, BRIDGE, "7", "81", key, text);
    }

    private JsonNode await(String id) throws Exception {
        for (int n = 0; n < 250; n++) {
            var result = call(200, request("GET", JOBS + "/" + id, BRIDGE, "7", "81", "any", ""));
            if (Set.of("SUCCEEDED", "FAILED", "CANCELLED").contains(result.path("status").asText())) return result;
            Thread.sleep(20);
        }
        return fail("Timed out");
    }

    @Test
    void browserAndBridgeCredentialsStaySeparate() throws Exception {
        for (String verb : List.of("POST", "GET", "DELETE")) {
            String path = verb.equals("POST") ? JOBS : JOBS + "/" + UUID.randomUUID();
            call(401, request(verb, path, "browser-test", "7", "81", "abcdefgh", BASIC));
        }
        call(401, request("POST", "/api/v1/orders/recognize", BRIDGE, "7", "81", "abcdefgh", BASIC));
        var local = call(200, request("POST", "/api/v1/orders/recognize", "browser-test", "7", "81","abcdefgh", BASIC));
        assertEquals("NO_CATALOG", local.at("/matches/0/0/status").asText());
    }

    @Test
    void validatesBeforeQueueing() throws Exception {
        call(400, submit("bad", BASIC));
        call(400, submit("abcdefgh", "{\"text\":2}"));
        call(400, submit("abcdefgh", "{\"text\":\"a\",\"profileId\":7}"));
        call(400, submit("abcdefgh", "{\"files\":[{\"name\":\"bad\",\"base64\":\"%\"}]}"));
        call(400, request("POST", JOBS, BRIDGE, "0", "81","abcdefgh", BASIC));
        call(413, submit("abcdefgh", "{\"text\":\"" + "a".repeat(10001) + "\"}"));
    }

    @Test
    void concurrentRetriesStayScopedToOneUserAndOnePayload() throws Exception {
        try (var pool = Executors.newFixedThreadPool(2)) {
            var post = submit("request-101", BASIC);
            Callable<JsonNode> send = () -> call(202, post);
            var one = pool.submit(send);
            var two = pool.submit(send);
            String id = one.get().path("id").asText();
            assertEquals(id, two.get().path("id").asText());
            var result = await(id);
            assertEquals("SUCCEEDED", result.path("status").asText());
            assertEquals(2, result.at("/result/matches/0/0/candidates").size());
            assertTrue(result.at("/result/requiresReview").asBoolean());
            assertEquals(id, call(202, post).path("id").asText());
            call(409, submit("request-101", BASIC.replace("2", "3")));
            for (var verb : List.of("GET", "DELETE")) {
                call(404, request(verb, JOBS + "/" + id, BRIDGE, "8", "81", "a", ""));
                call(404, request(verb, JOBS + "/" + id, BRIDGE, "7", "82", "a", ""));
            }
            call(409, request("DELETE", JOBS + "/" + id, BRIDGE, "7", "81", "a", ""));
            var other = call(202, request("POST", JOBS, BRIDGE, "8", "81", "request-101", BASIC));
            assertNotEquals(id, other.path("id").asText());
        }
    }

    @Test
    void workbookRoundTripAndInputErasure() throws Exception {
        var bytes = new ClassPathResource("static/example.xlsx").getContentAsByteArray();
        String body = json.writeValueAsString(Map.of("files", List.of(Map.of("name", "a.xlsx", "base64", bytes))));
        String id = call(202, submit("request-202", body)).path("id").asText();
        var result = await(id);
        assertEquals(2, result.at("/result/orders").size());
        assertEquals("MATCHED", result.at("/result/matches/0/0/status").asText());
        var saved = Files.readAllBytes(work.resolve("jobs-v1/" + id + ".job"));
        assertTrue(json.readTree(saved).path("input").isNull());
    }

    @Test
    void failedTaskReturnsTypedErrorAndNeverFallsBackToSuccess() throws Exception {
        String id = call(202, submit("request-303", "{\"text\":\"单行缺失单位\"}")).path("id").asText();
        var result = await(id);
        assertEquals("FAILED", result.path("status").asText());
        assertTrue(result.path("result").isNull());
        assertEquals("DEMO_FORMAT", result.at("/error/code").asText());
    }
}
