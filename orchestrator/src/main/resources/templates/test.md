## Test Plan
Unit coverage for the behaviour introduced by the code change, following the module's existing
JUnit 5 conventions. Scenario class: {{scenarioTag}}.

## Changed Files

### FILE: urlshortener/src/test/java/com/schwab/urlshortener/dto/LinkStatusResponseTest.java
```java
package com.schwab.urlshortener.dto;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.assertj.core.api.Assertions.assertThat;

class LinkStatusResponseTest {

    @Test
    void isExpired_isFalseWhenTheLinkHasNoExpiry() {
        LinkStatusResponse response = new LinkStatusResponse(
                "abc1234", "https://example.com", Instant.now(), null);

        assertThat(response.isExpired()).isFalse();
    }

    @Test
    void isExpired_isFalseWhileTheExpiryIsStillInTheFuture() {
        LinkStatusResponse response = new LinkStatusResponse(
                "abc1234", "https://example.com", Instant.now(),
                Instant.now().plus(1, ChronoUnit.HOURS));

        assertThat(response.isExpired()).isFalse();
    }

    @Test
    void isExpired_isTrueOnceTheExpiryHasPassed() {
        LinkStatusResponse response = new LinkStatusResponse(
                "abc1234", "https://example.com", Instant.now().minus(2, ChronoUnit.HOURS),
                Instant.now().minus(1, ChronoUnit.HOURS));

        assertThat(response.isExpired()).isTrue();
    }

    @Test
    void record_exposesTheValuesItWasConstructedWith() {
        Instant createdAt = Instant.now();
        LinkStatusResponse response = new LinkStatusResponse(
                "abc1234", "https://example.com", createdAt, null);

        assertThat(response.shortCode()).isEqualTo("abc1234");
        assertThat(response.longUrl()).isEqualTo("https://example.com");
        assertThat(response.createdAt()).isEqualTo(createdAt);
        assertThat(response.expiresAt()).isNull();
    }
}
```

## Coverage Notes
The no-expiry, not-yet-expired, and already-expired paths are each covered, along with the record's
accessors. Regression risk to existing behaviour is covered by the module's pre-existing tests,
which must stay green.

## Open Questions
{{openQuestions}}
