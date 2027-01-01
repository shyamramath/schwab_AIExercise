## Normalized Problem Statement
Extend the existing link-creation flow with two independent capabilities: (1) an optional caller-supplied `alias` that becomes the short code itself, validated against `^[A-Za-z0-9_-]{3,32}$`, checked case-sensitively for collisions against every code already in use (generated or alias-assigned) and against a configurable reserved-word list, rejecting conflicts with `409 Conflict`; and (2) an optional `Idempotency-Key` request header on the same creation endpoint that makes repeated creation calls safe — a replayed request (same key, same SHA-256 fingerprint of the normalized body) returns the exact original `201 Created` response with no new row created, a reused key with a different body returns `409 Conflict`, and a key becomes eligible for reuse once a configurable TTL (default 24h) has elapsed since it was first recorded, checked by timestamp comparison at lookup time with no background expiry sweep.

## Scope
- New optional `alias` field on the link-creation request DTO.
- Alias format validation (`^[A-Za-z0-9_-]{3,32}$`, case-sensitive), returning `400` on mismatch.
- Alias uniqueness check against the full population of existing codes (both generated and alias-assigned), returning `409` on collision.
- Configurable reserved-alias list (default: `api`, `h2-console`, `actuator`, `error`, `favicon.ico`), returning `409` when the requested alias matches an entry.
- Optional `Idempotency-Key` header support on the creation endpoint only.
- SHA-256 fingerprinting of the normalized request body for idempotency comparison.
- New persistence for idempotency records (key, fingerprint, stored response, creation timestamp) as an additive schema change.
- Exact replay of the original response (status + body) on a matching key+fingerprint, with no indication to the caller that it was a replay.
- `409 Conflict` when the same key is replayed with a differing fingerprint.
- Configurable idempotency TTL (default 24h), enforced purely by timestamp comparison at lookup — no scheduled cleanup.
- New `@ConfigurationProperties` records for the reserved-alias list and the idempotency TTL.
- New/extended domain exceptions (`AliasTakenException`, `ReservedAliasException`, `IdempotencyConflictException`, etc.) mapped to `ProblemDetail` via the existing `@RestControllerAdvice`.

## Open Questions
- Q: When a creation attempt under a given Idempotency-Key fails (e.g., alias taken, alias reserved, invalid alias format), should that failure be cached against the key so a retry with the same key+body replays the same failure verbatim — or should only successful creations be idempotency-protected, so a retry after a failure always re-validates from scratch?
  WHY: This determines the shape of the idempotency store (whether it must persist failure status+body for every outcome, not just successes) and the observable retry semantics (a caller who retries after fixing nothing would either get the same error replayed forever, or get a fresh validation attempt each time). It changes both the data model and the API's observable behavior, so it isn't safe to default.

## Assumptions
- The normalized-body fingerprint is computed by parsing the request JSON and re-serializing it canonically (e.g., sorted keys, no insignificant whitespace) before hashing; this is the standard interpretation of "normalised body" and doesn't change the documented contract (match vs. mismatch), only the internal comparison mechanism.
- The `Idempotency-Key` header value is treated as an opaque, non-empty string with no required format (not restricted to UUID); any reasonable value is accepted, consistent with common idempotency-key implementations, and this only affects an internal VARCHAR column, not the API contract.
- The `Idempotency-Key` header is optional: omitting it preserves today's behavior (each call creates a new link, subject only to the alias/uniqueness rules), since the feature request frames it as retry-safety, not a mandatory field.
- Processing order for a creation request is: request-shape validation (400) → idempotency-key lookup/replay check → alias format/reserved/uniqueness checks (409). This is a reasonable, conventional ordering (syntax before business rules) and doesn't alter any documented response code or body.
- Reserved-alias matching is case-sensitive exact string match against the configured list (consistent with the stated case-sensitive alias matching), so `API` would not match the reserved entry `api` unless separately configured.
- Successful alias-based creation returns the same response shape and `201 Created` status as generated-code creation, with the alias populating the code field; no new response fields are introduced.
- A new configuration key (e.g., `app.shortener.reserved-aliases` and an idempotency TTL key) will need to be added to `application.yml` beyond those already seeded, since no existing key covers these; this is additive and does not conflict with seeded configuration.

## Acceptance Criteria
- `POST` create with a valid, untaken, non-reserved `alias` → `201 Created`, response's short code equals the supplied alias.
- `POST` create with an alias not matching `^[A-Za-z0-9_-]{3,32}$` → `400 Bad Request` with a `ProblemDetail` body.
- `POST` create with an alias already assigned to any existing link (generated or custom) → `409 Conflict`.
- `POST` create with an alias exactly matching an entry in the configured reserved list → `409 Conflict`.
- `POST` create without an `Idempotency-Key` header behaves exactly as before this change: every call creates a new link (subject to alias rules).
- Two identical `POST` create requests (same body) with the same `Idempotency-Key` → identical `201 Created` status and body on both calls, and exactly one link row persisted.
- Two `POST` create requests with the same `Idempotency-Key` but different normalized bodies → second call returns `409 Conflict`.
- A `POST` create reusing an `Idempotency-Key` after the configured TTL has elapsed since its first use is treated as a brand-new request (no replay, no conflict against the stale fingerprint).
- The idempotency TTL is configurable via application properties and defaults to 24 hours when unset.
- The reserved-alias list is configurable via application properties and defaults to `api`, `h2-console`, `actuator`, `error`, `favicon.ico` when unset.
- The new idempotency-record table is created via an additive schema change compatible with `ddl-auto: update` (no modification to existing tables/columns).
- All new failure conditions (invalid alias, alias taken, reserved alias, idempotency conflict) are surfaced through the existing `@RestControllerAdvice` as `ProblemDetail` responses with the status codes specified above.