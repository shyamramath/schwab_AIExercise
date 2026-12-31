package com.schwab.urlshortener.service;

import com.schwab.urlshortener.config.RateLimitProperties;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RateLimiterServiceTest {

    @Test
    void tryConsume_allowsUpToCapacityThenBlocks() {
        RateLimitProperties properties = new RateLimitProperties();
        properties.setCapacity(3);
        properties.setRefillTokens(3);
        properties.setRefillPeriodSeconds(60);
        RateLimiterService service = new RateLimiterService(properties);

        assertThat(service.tryConsume("client-a")).isTrue();
        assertThat(service.tryConsume("client-a")).isTrue();
        assertThat(service.tryConsume("client-a")).isTrue();
        assertThat(service.tryConsume("client-a")).isFalse();
    }

    @Test
    void tryConsume_tracksSeparateBucketsPerClient() {
        RateLimitProperties properties = new RateLimitProperties();
        properties.setCapacity(1);
        properties.setRefillTokens(1);
        properties.setRefillPeriodSeconds(60);
        RateLimiterService service = new RateLimiterService(properties);

        assertThat(service.tryConsume("client-a")).isTrue();
        assertThat(service.tryConsume("client-b")).isTrue();
        assertThat(service.tryConsume("client-a")).isFalse();
        assertThat(service.trackedClientCount()).isEqualTo(2);
    }
}
