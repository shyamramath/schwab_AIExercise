package com.schwab.urlshortener.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Binds {@code app.shortener.*} configuration. Every field is validated in the compact
 * constructor so a missing or invalid value fails application startup rather than surfacing
 * as a null-pointer or silent misbehaviour on first request.
 */
@ConfigurationProperties(prefix = "app.shortener")
public record ShortenerProperties(
    String baseUrl,
    int codeLength,
    int codeGenerationMaxAttempts
) {

    public ShortenerProperties {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalStateException("app.shortener.base-url must be set");
        }
        if (codeLength <= 0) {
            throw new IllegalStateException("app.shortener.code-length must be positive");
        }
        if (codeGenerationMaxAttempts <= 0) {
            throw new IllegalStateException("app.shortener.code-generation-max-attempts must be positive");
        }
    }
}
