package com.schwab.urlshortener.dto;

import java.time.Instant;

public record ShortLinkResponse(
    String code,
    String shortUrl,
    String longUrl,
    Instant createdAt
) {
}
