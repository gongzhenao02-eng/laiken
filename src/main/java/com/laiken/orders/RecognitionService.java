package com.laiken.orders;

import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Semaphore;

@Service
class RecognitionService {
    private final OrderSettings settings;
    private final ExcelReader excel;
    private final ImageReaderService images;
    private final DemoExtractor demo;
    private final ModelClient model;
    private final CatalogService catalog;
    private final Semaphore permits;

    record Result(String requestId, String mode, boolean requiresReview, List<String> warnings,
                  List<Draft.Order> orders, List<List<CatalogService.Match>> matches) {}

    RecognitionService(OrderSettings settings, ExcelReader excel, ImageReaderService images,
                       DemoExtractor demo, ModelClient model, CatalogService catalog) {
        this.settings = settings;
        this.excel = excel;
        this.images = images;
        this.demo = demo;
        this.model = model;
        this.catalog = catalog;
        this.permits = new Semaphore(settings.concurrency(), true);
    }

    Result process(String requestId, String tenant, RecognitionInput input) {
        if (!permits.tryAcquire()) {
            throw new ApiException(429, "BUSY", "识别任务已满，请稍后再试。");
        }
        return execute(requestId, tenant, input);
    }

    Result background(String id, String tenant, RecognitionInput input) throws InterruptedException {
        permits.acquire();
        return execute(id, tenant, input);
    }

    private Result execute(String id, String tenant, RecognitionInput input) {
        try {
            String mode = settings.activeMode();
            if ("unconfigured".equals(mode)) {
                throw new ApiException(503, "CONFIGURATION_ERROR", "请检查识别服务配置。");
            }
            Source source = prepare(input);
            Draft draft = "demo".equals(mode) ? demo.extract(source) : model.extract(source);
            List<String> flags = Review.validate(draft, source);
            var matches = catalog.match(tenant, draft);
            return new Result(id, mode, true, flags, draft.orders(), matches);
        } finally {
            permits.release();
        }
    }

    private Source prepare(RecognitionInput input) {
        String text = input.text().strip();
        var files = input.files();
        if (!files.isEmpty() && files.getFirst().sheet()) {
            return new Source(text, excel.read(files.getFirst().bytes()), List.of());
        }
        List<String> urls = new ArrayList<>();
        long size = 0;
        for (var file : files) {
            String url = images.dataUrl(file.bytes());
            size += url.length();
            if (size > 32L * 1024 * 1024) {
                throw new ApiException(413, "IMAGES_TOO_LARGE", "转换后的图片过大，请分批上传。");
            }
            urls.add(url);
        }
        return new Source(text, "", urls);
    }
}
