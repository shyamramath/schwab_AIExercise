package com.schwab.urlshortener.service;

import com.schwab.urlshortener.config.RateLimitProperties;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Simple per-client token bucket rate limiter, keyed by an arbitrary client key
 * (typically the caller's IP address).
 *
 * Known limitation: buckets are never evicted once created, so a client key that
 * sends one request and never returns still occupies memory indefinitely. Acceptable
 * for this prototype's traffic volumes; flagged in docs/TESTING.md as a scale risk to
 * revisit (e.g. periodic sweep of idle buckets) before production use.
 */
@Service
public class RateLimiterService {

    private final RateLimitProperties properties;
    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();

    public RateLimiterService(RateLimitProperties properties) {
        this.properties = properties;
    }

    public boolean tryConsume(String clientKey) {
        Bucket bucket = buckets.computeIfAbsent(clientKey, k -> new Bucket(properties.getCapacity()));
        return bucket.tryConsume(properties);
    }

    int trackedClientCount() {
        return buckets.size();
    }

    private static final class Bucket {
        private double tokens;
        private Instant lastRefill;

        Bucket(int initialTokens) {
            this.tokens = initialTokens;
            this.lastRefill = Instant.now();
        }

        synchronized boolean tryConsume(RateLimitProperties properties) {
            refill(properties);
            if (tokens >= 1.0) {
                tokens -= 1.0;
                return true;
            }
            return false;
        }

        private void refill(RateLimitProperties properties) {
            Instant now = Instant.now();
            double elapsedSeconds = java.time.Duration.between(lastRefill, now).toMillis() / 1000.0;
            double refillRatePerSecond = (double) properties.getRefillTokens() / properties.getRefillPeriodSeconds();
            double tokensToAdd = elapsedSeconds * refillRatePerSecond;
            if (tokensToAdd > 0) {
                tokens = Math.min(properties.getCapacity(), tokens + tokensToAdd);
                lastRefill = now;
            }
        }
    }
}
