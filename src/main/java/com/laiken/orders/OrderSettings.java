package com.laiken.orders;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.net.URI;
import java.util.Set;

@ConfigurationProperties("orders")
record OrderSettings(String mode, String serviceToken, String endpoint, String model,
                     String apiKey, int timeoutSeconds, int concurrency) {
    OrderSettings {
        if (timeoutSeconds < 1 || timeoutSeconds > 180 || concurrency < 1 || concurrency > 16) {
            throw new IllegalArgumentException("Invalid timeout (1–180 s) or concurrency (1–16)");
        }
    }

    String activeMode() {
        if ("demo".equals(mode)) return "demo";
        if (!"live".equals(mode) || model.isBlank() || apiKey.isBlank() || serviceToken.isBlank()
                || apiKey.equals(serviceToken)) return "unconfigured";
        try {
            URI uri = URI.create(endpoint);
            if (uri.getHost() == null || uri.getUserInfo() != null || uri.getFragment() != null
                    || uri.getQuery() != null) return "unconfigured";
            boolean local = Set.of("127.0.0.1", "localhost", "[::1]").contains(uri.getHost());
            if ("https".equals(uri.getScheme()) || (local && "http".equals(uri.getScheme()))) {
                return "live";
            }
        } catch (IllegalArgumentException ignored) {
            // The health response must never echo credentials or the provider URL.
        }
        return "unconfigured";
    }

    @Override
    public String toString() {
        return "OrderSettings[mode=" + activeMode() + "]";
    }
}
