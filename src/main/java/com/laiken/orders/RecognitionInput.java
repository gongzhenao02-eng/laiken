package com.laiken.orders;

import java.util.List;
import java.util.Locale;

/** Binary data never leaves this service as an original workbook or an unprocessed photo. */
record RecognitionInput(String text, List<File> files) {
    static final int MAX_FILE = 8 * 1024 * 1024;
    static final int MAX_TEXT = 10_000;
    static final int MAX_FILES = 4;

    record File(String name, byte[] bytes) {
        boolean sheet() {
            String lower = String.valueOf(name).toLowerCase(Locale.ROOT);
            return lower.endsWith(".xlsx") || lower.endsWith(".xls");
        }
        @Override public String toString() { return "File[redacted]"; }
    }

    RecognitionInput {
        text = text == null ? "" : text;
        files = files == null ? List.of() : List.copyOf(files);
        if (text.length() > MAX_TEXT) {
            throw new ApiException(413, "TEXT_TOO_LONG", "文字最多 10000 个字符。");
        }
        if (files.isEmpty() && text.isBlank()) {
            throw new ApiException(400, "EMPTY_INPUT", "请提交文字或文件。");
        }
        if (files.size() > MAX_FILES || files.stream().mapToLong(f -> f.bytes.length).sum() > MAX_FILE * 2L
                || files.stream().anyMatch(f -> f.bytes.length > MAX_FILE)) {
            throw new ApiException(413, "UPLOAD_TOO_LARGE", "最多 4 张图片，单文件 8 MiB，总计 16 MiB。");
        }
        if (files.stream().anyMatch(f -> f.bytes.length == 0)) {
            throw new ApiException(400, "EMPTY_FILE", "文件不能为空。");
        }
        if (files.size() != 1 && files.stream().anyMatch(File::sheet)) {
            throw new ApiException(400, "MIXED_FILES", "每次请上传一个 Excel 文件或一组图片。");
        }
    }

    @Override public String toString() { return "RecognitionInput[files=" + files.size() + "]"; }
}
