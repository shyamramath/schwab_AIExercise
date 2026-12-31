package com.schwab.urlshortener.dto;

import java.time.Instant;
import java.util.Map;

public record AnalyticsResponse(
        String code,
        long clickCount,
        Instant lastAccessedAt,
        Map<String, Long> topReferrers
) {
}
