package com.laiken.orders;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import com.laiken.orders.RecognitionService.Result;

import static org.springframework.http.MediaType.*;

@RestController
class RecognitionController {
    private static final String PATH = "/api/v1/orders/recognize";
    private final OrderSettings settings;
    private final RecognitionService recognition;
    private final ObjectMapper json;

    RecognitionController(OrderSettings settings, RecognitionService recognition, ObjectMapper json) {
        this.settings = settings;
        this.recognition = recognition;
        this.json = json;
    }

    record Health(String status, String mode, boolean authRequired) {}

    @GetMapping("/health")
    Health health() {
        return new Health("UP", settings.activeMode(), !settings.serviceToken().isBlank());
    }

    @PostMapping(path = PATH, consumes = APPLICATION_JSON_VALUE)
    Result text(HttpServletRequest request) {
        try {
            // The multipart limits do not cover JSON or chunked transfer.
            byte[] body = request.getInputStream().readNBytes(65_537);
            if (body.length > 65_536) throw new ApiException(413, "JSON_TOO_LARGE", "JSON 请求体不能超过 64 KiB。");
            var root = json.readTree(body);
            if (root != null && root.size() == 1 && root.path("text").isTextual()) {
                return recognize(request, root.get("text").textValue(), List.of());
            }
        } catch (IOException ignored) {
            // Never include the parser's source excerpt in a response.
        }
        throw new ApiException(400, "BAD_JSON", "请提交仅含 text 字符串的 JSON 对象。");
    }

    @PostMapping(path = PATH, consumes = MULTIPART_FORM_DATA_VALUE)
    Result upload(MultipartHttpServletRequest request) {
        if (request.getMultiFileMap().keySet().stream().anyMatch(k -> !k.equals("files"))
                || request.getParameterMap().keySet().stream().anyMatch(k -> !k.equals("text"))
                || (request.getParameterValues("text") != null && request.getParameterValues("text").length > 1)) {
            throw new ApiException(400, "BAD_FIELDS", "仅支持一个 text 字段和可重复的 files 字段。");
        }
        return recognize(request, request.getParameter("text"), request.getFiles("files"));
    }

    private Result recognize(HttpServletRequest request, String raw, List<MultipartFile> files) {
        List<RecognitionInput.File> uploads = new ArrayList<>();
        try {
            for (MultipartFile file : files) {
                uploads.add(new RecognitionInput.File(file.getOriginalFilename(), file.getBytes()));
            }
        } catch (IOException e) {
            throw new ApiException(400, "FILE_IO", "文件读取失败。");
        }
        var input = new RecognitionInput(raw, uploads);
        return recognition.process((String) request.getAttribute("requestId"), "default", input);
    }
}
