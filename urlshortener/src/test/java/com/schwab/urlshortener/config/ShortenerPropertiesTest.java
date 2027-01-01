package com.schwab.urlshortener.config;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class ShortenerPropertiesTest {

    @Test
    void constructor_storesAllProvidedValues() {
        ShortenerProperties properties = new ShortenerProperties(
            "http://localhost:8080", 7, 5, Set.of("api", "h2-console"), Duration.ofHours(24));

        assertThat(properties.baseUrl()).isEqualTo("http://localhost:8080");
        assertThat(properties.codeLength()).isEqualTo(7);
        assertThat(properties.codeGenerationMaxAttempts()).isEqualTo(5);
        assertThat(properties.reservedAliases()).containsExactlyInAnyOrder("api", "h2-console");
        assertThat(properties.idempotencyKeyTtl()).isEqualTo(Duration.ofHours(24));
    }
}
