package com.laiken.orders;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Set;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Private service-to-service API. Browser credentials never grant a tenant context. */
@RestController
@RequestMapping("/api/v1/jobs")
class JobController {
    private static final int MAX_JSON = 23 * 1024 * 1024;
    private static final Pattern DIGITS = Pattern.compile("[1-9][0-9]{0,18}");
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9._-]{8,100}");
    private final ObjectMapper json;
    private final JobService jobs;
    private final byte[] expected;

    JobController(ObjectMapper json, JobService jobs, @Value("${ORDER_BRIDGE_TOKEN:}") String token) {
        this.json = json;
        this.jobs = jobs;
        this.expected = ("Bearer " + token).getBytes(UTF_8);
    }

    @PostMapping(consumes = "application/json")
    @ResponseStatus(HttpStatus.ACCEPTED)
    JobService.View submit(HttpServletRequest request) {
        var owner = owner(request);
        String key = header(request, "Idempotency-Key");
        if (!KEY.matcher(key).matches()) {
            throw new ApiException(400, "BAD_KEY", "需提供 8–100 位的有效幂等键。");
        }
        return jobs.submit(owner, key, parse(request));
    }

    @GetMapping("/{id}")
    JobService.View get(HttpServletRequest request, @PathVariable String id) {
        return jobs.get(owner(request), id);
    }

    @DeleteMapping("/{id}")
    JobService.View cancel(HttpServletRequest request, @PathVariable String id) {
        return jobs.cancel(owner(request), id);
    }

    private JobService.Owner owner(HttpServletRequest request) {
        if (!jobs.enabled()) throw JobService.missing();
        if (!MessageDigest.isEqual(expected, header(request, "Authorization").getBytes(UTF_8))) {
            throw new ApiException(401, "UNAUTHORIZED", "无效的服务凭据。");
        }
        String tenant = header(request, "X-Profile-Id");
        String user = header(request, "X-Operator-Id");
        if (request.getQueryString() != null || !DIGITS.matcher(tenant).matches() || !DIGITS.matcher(user).matches()) {
            throw new ApiException(400, "BAD_CONTEXT", "需要合法的账套与操作员上下文，请勿附加查询参数。");
        }
        return new JobService.Owner(tenant, user);
    }

    private static String header(HttpServletRequest request, String name) {
        var values = Collections.list(request.getHeaders(name));
        return values.size() == 1 ? values.getFirst() : "";
    }

    private RecognitionInput parse(HttpServletRequest request) {
        try {
            if (request.getContentLengthLong() > MAX_JSON) throw tooLarge();
            byte[] bytes = request.getInputStream().readNBytes(MAX_JSON + 1);
            if (bytes.length > MAX_JSON) throw tooLarge();
            var root = json.readTree(bytes);
            if (root == null || !root.isObject() || (root.hasNonNull("text") && !root.get("text").isTextual())) {
                throw invalid();
            }
            var fields = root.fieldNames();
            while (fields.hasNext()) {
                if (!Set.of("text", "files").contains(fields.next())) throw invalid();
            }
            var files = new ArrayList<RecognitionInput.File>();
            if (root.hasNonNull("files")) {
                JsonNode list = root.get("files");
                if (!list.isArray()) throw invalid();
                if (list.size() > RecognitionInput.MAX_FILES) throw tooLarge();
                for (var item : list) {
                    if (item.size() != 2 || !item.path("name").isTextual() || !item.path("base64").isTextual()
                            || item.path("name").asText().isBlank() || item.path("name").asText().length() > 255) {
                        throw invalid();
                    }
                    byte[] data = Base64.getDecoder().decode(item.get("base64").textValue());
                    files.add(new RecognitionInput.File(item.get("name").textValue(), data));
                }
            }
            return new RecognitionInput(root.path("text").textValue(), files);
        } catch (IOException | IllegalArgumentException e) {
            throw invalid();
        }
    }

    private static ApiException invalid() {
        return new ApiException(400, "BAD_JOB_INPUT", "请检查 text 和 files 数组，每个文件仅包含 name 和 base64。");
    }

    private static ApiException tooLarge() {
        return new ApiException(413, "UPLOAD_TOO_LARGE", "提交超限，最多 4 份文件，JSON 最多 23 MiB。");
    }
}
