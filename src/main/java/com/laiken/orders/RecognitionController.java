package com.laiken.orders;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.springframework.http.MediaType.*;

@RestController
class RecognitionController {
    private static final String PATH = "/api/v1/orders/recognize";
    private final OrderSettings settings;
    private final ExcelReader excel;
    private final ImageReaderService images;
    private final DemoExtractor demo;
    private final ModelClient model;
    private final ObjectMapper json;

    RecognitionController(OrderSettings settings, ExcelReader excel, ImageReaderService images,
                          DemoExtractor demo, ModelClient model, ObjectMapper json) {
        this.settings = settings;
        this.excel = excel;
        this.images = images;
        this.demo = demo;
        this.model = model;
        this.json = json;
    }

    record Health(String status, String mode, boolean authRequired) {}
    record Result(String requestId, String mode, boolean requiresReview, List<String> warnings,
                  List<Draft.Order> orders) {}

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
        String text = raw == null ? "" : raw;
        if (text.length() > 10000) throw new ApiException(413, "TEXT_TOO_LONG", "文字最多 10000 个字符。");
        if (files.isEmpty() && text.isBlank()) throw new ApiException(400, "EMPTY_INPUT", "请提交文字或文件。");
        if (files.size() > 4 || files.stream().mapToLong(MultipartFile::getSize).sum() > 16L * 1024 * 1024
                || files.stream().anyMatch(f -> f.getSize() > 8L * 1024 * 1024)) {
            throw new ApiException(413, "UPLOAD_TOO_LARGE", "最多 4 张图片，单文件 8 MiB，总计 16 MiB。");
        }
        if (files.stream().anyMatch(MultipartFile::isEmpty)) {
            throw new ApiException(400, "EMPTY_FILE", "文件不能为空。");
        }
        boolean spreadsheet = files.stream().anyMatch(RecognitionController::isSheet);
        if (spreadsheet && files.size() != 1) {
            throw new ApiException(400, "MIXED_FILES", "每次请上传一个 Excel 文件或一组图片。");
        }
        String mode = settings.activeMode();
        String sheet = "";
        List<String> urls = new ArrayList<>();
        try {
            if (spreadsheet) {
                sheet = excel.read(files.getFirst().getBytes());
            } else {
                long size = 0;
                for (MultipartFile file : files) {
                    String url = images.dataUrl(file.getBytes());
                    size += url.length();
                    if (size > 32L * 1024 * 1024) {
                        throw new ApiException(413, "IMAGES_TOO_LARGE", "转换后的图片过大，请分批上传。");
                    }
                    urls.add(url);
                }
            }
        } catch (IOException e) {
            throw new ApiException(400, "FILE_IO", "文件读取失败。");
        }
        Source source = new Source(text.strip(), sheet, urls);
        Draft draft = "demo".equals(mode) ? demo.extract(source) : model.extract(source);
        return new Result((String) request.getAttribute("requestId"), mode, true,
                Review.validate(draft, source), draft.orders());
    }

    private static boolean isSheet(MultipartFile f) {
        String filename = String.valueOf(f.getOriginalFilename()).toLowerCase(Locale.ROOT);
        return filename.endsWith(".xlsx") || filename.endsWith(".xls");
    }
}
