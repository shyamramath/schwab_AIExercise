package com.schwab.urlshortener.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;
import java.util.Set;

/**
 * Binds the {@code app.shortener.*} configuration block. Every field carries a default so a
 * missing key surfaces as a documented fallback rather than a {@code NullPointerException} at
 * first use.
 */
@ConfigurationProperties(prefix = "app.shortener")
public record ShortenerProperties(
    @DefaultValue("http://localhost:8080") String baseUrl,
    @DefaultValue("7") int codeLength,
    @DefaultValue("5") int codeGenerationMaxAttempts,
    @DefaultValue({"api", "h2-console", "actuator", "error", "favicon.ico"}) Set<String> reservedAliases,
    @DefaultValue("24h") Duration idempotencyKeyTtl
) {
}
