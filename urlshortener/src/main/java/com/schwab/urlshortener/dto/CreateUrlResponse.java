package com.schwab.urlshortener.dto;

import java.time.Instant;

public record CreateUrlResponse(
        String code,
        String shortUrl,
        String longUrl,
        Instant createdAt,
        Instant expiresAt
) {
}
