package com.laiken.orders;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;

import java.util.Map;

@RestControllerAdvice
class ApiErrors {
    private static final Logger log = LoggerFactory.getLogger(ApiErrors.class);

    @ExceptionHandler(Exception.class)
    ResponseEntity<Map<String, String>> handle(Exception failure, HttpServletRequest request) {
        String id = String.valueOf(request.getAttribute("requestId"));
        ApiException error = switch (failure) {
            case ApiException e -> e;
            case MaxUploadSizeExceededException e -> new ApiException(413, "UPLOAD_TOO_LARGE", "上传文件过大。");
            case MultipartException e -> new ApiException(400, "BAD_MULTIPART", "无法读取上传内容。");
            case HttpMessageNotReadableException e -> new ApiException(400, "BAD_JSON", "请检查 JSON 格式及字段。");
            case ErrorResponse e -> new ApiException(e.getStatusCode().value(), "HTTP_ERROR", "请检查路径、请求方法和内容类型。");
            default -> new ApiException(500, "INTERNAL_ERROR", "处理失败，请凭请求编号联系管理员。");
        };
        if (error.status >= 500) {
            log.warn("requestId={} code={} type={}", id, error.code, failure.getClass().getSimpleName());
        }
        return ResponseEntity.status(error.status)
                .body(Map.of("requestId", id, "code", error.code, "message", error.getMessage()));
    }
}
