package com.schwab.urlshortener.config;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ShortenerPropertiesTest {

    @Test
    void constructor_acceptsValidValues() {
        ShortenerProperties properties = new ShortenerProperties("http://localhost:8080", 7, 5);

        assertThat(properties.baseUrl()).isEqualTo("http://localhost:8080");
        assertThat(properties.codeLength()).isEqualTo(7);
        assertThat(properties.codeGenerationMaxAttempts()).isEqualTo(5);
    }

    @Test
    void constructor_rejectsBlankBaseUrl() {
        assertThatThrownBy(() -> new ShortenerProperties("   ", 7, 5))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("base-url");
    }

    @Test
    void constructor_rejectsNullBaseUrl() {
        assertThatThrownBy(() -> new ShortenerProperties(null, 7, 5))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("base-url");
    }

    @Test
    void constructor_rejectsNonPositiveCodeLength() {
        assertThatThrownBy(() -> new ShortenerProperties("http://localhost:8080", 0, 5))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("code-length");
    }

    @Test
    void constructor_rejectsNonPositiveMaxAttempts() {
        assertThatThrownBy(() -> new ShortenerProperties("http://localhost:8080", 7, 0))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("code-generation-max-attempts");
    }
}
