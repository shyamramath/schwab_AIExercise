## Change Summary
Implements the approved design for the `{{scenarioTag}}` change within the existing module layering.
No new dependencies and no destructive schema operations. The change is additive: it introduces a
response type for the new surface without altering any existing class.

## Changed Files

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/dto/LinkStatusResponse.java
```java
package com.schwab.urlshortener.dto;

import java.time.Instant;

/**
 * Status of a short link as reported by the status endpoint.
 *
 * @param shortCode the short code itself, which is also the primary key
 * @param longUrl   the destination the code resolves to
 * @param createdAt when the link was created
 * @param expiresAt when the link stops resolving, or null if it never expires
 */
public record LinkStatusResponse(String shortCode, String longUrl, Instant createdAt, Instant expiresAt) {

    /** True when the link has an expiry that has already passed. */
    public boolean isExpired() {
        return expiresAt != null && expiresAt.isBefore(Instant.now());
    }
}
```

## Migration Notes
Schema changes are additive only - new nullable columns via the existing auto-DDL setting. No table
or column is removed and no rows are deleted, so the deploy cannot lose data.

## Rollback Plan
Revert the commit. Because the change is additive, the previous build runs unmodified against the
same schema.

## Open Questions
{{openQuestions}}
