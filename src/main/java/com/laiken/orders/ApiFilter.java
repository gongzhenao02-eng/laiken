package com.laiken.orders;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.security.MessageDigest;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Semaphore;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Authenticate and bound work before the servlet attempts to parse uploaded files. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
class ApiFilter extends OncePerRequestFilter {
    private final OrderSettings settings;
    private final ObjectMapper json;
    private final Semaphore slots;
    private final Semaphore jobUploads = new Semaphore(2);

    ApiFilter(OrderSettings settings, ObjectMapper json) {
        this.settings = settings;
        this.json = json;
        this.slots = new Semaphore(settings.concurrency());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String id = UUID.randomUUID().toString();
        req.setAttribute("requestId", id);
        res.setHeader("X-Request-Id", id);
        res.setHeader("Cache-Control", "no-store");
        res.setHeader("X-Content-Type-Options", "nosniff");
        res.setHeader("Referrer-Policy", "no-referrer");
        res.setHeader("Content-Security-Policy", "default-src 'self'; img-src 'self' blob: data:; "
                + "frame-ancestors 'none'; base-uri 'none'; form-action 'self'; object-src 'none'");
        // The job controller authenticates every verb with a separate server credential.
        if (req.getRequestURI().equals(req.getContextPath() + "/api/v1/jobs")
                && "POST".equals(req.getMethod())) {
            if (!jobUploads.tryAcquire()) {
                reject(res, id, 429, "BUSY", "提交任务过多，请稍后再试。");
                return;
            }
            try {
                chain.doFilter(req, res);
            } finally {
                jobUploads.release();
            }
            return;
        }
        if (!"POST".equals(req.getMethod())) {
            chain.doFilter(req, res);
            return;
        }
        if ("unconfigured".equals(settings.activeMode())) {
            reject(res, id, 503, "CONFIGURATION_ERROR", "服务配置不完整，请检查模型及独立的服务令牌。");
            return;
        }
        String token = settings.serviceToken();
        String header = req.getHeader("Authorization");
        if (!token.isBlank() && (header == null || !MessageDigest.isEqual(
                ("Bearer " + token).getBytes(UTF_8), header.getBytes(UTF_8)))) {
            res.setHeader("WWW-Authenticate", "Bearer");
            reject(res, id, 401, "UNAUTHORIZED", "请检查服务令牌。");
            return;
        }
        if (req.getQueryString() != null) {
            reject(res, id, 400, "QUERY_NOT_ALLOWED", "请在请求体中提交订单。");
            return;
        }
        if (!slots.tryAcquire()) {
            res.setHeader("Retry-After", "5");
            reject(res, id, 429, "BUSY", "识别任务已满，请稍后再试。");
            return;
        }
        try {
            chain.doFilter(req, res);
        } finally {
            slots.release();
        }
    }

    private void reject(HttpServletResponse res, String id, int status, String code, String message)
            throws IOException {
        res.setStatus(status);
        res.setContentType("application/json;charset=UTF-8");
        json.writeValue(res.getOutputStream(), Map.of("requestId", id, "code", code, "message", message));
    }
}
