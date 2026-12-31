package com.schwab.urlshortener.dto;

import java.time.Instant;

public record UrlMetadataResponse(
        String code,
        String longUrl,
        Instant createdAt,
        Instant expiresAt,
        boolean active
) {
}
