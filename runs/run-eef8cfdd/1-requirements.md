## Normalized Problem Statement
Extend the existing link-creation flow to accept an optional, caller-supplied alias as the short code (validated against a fixed pattern, rejected with 409 if already taken or on a reserved list) and to accept an optional `Idempotency-Key` header that makes repeated creation requests safe: a first request with a key persists the key together with a SHA-256 fingerprint of the normalized body in the same transaction as the link insert; a replay with the same key and matching fingerprint returns the exact original response (status and body) without creating a second link; a replay with the same key and a different fingerprint returns 409; a key not found or past its configurable expiry window (default 24h) is treated as a fresh request; and failed creation attempts write no idempotency record at all, so retries after failure always re-validate from scratch.

## Scope
- Add an optional `alias` field to the link-creation request DTO, validated against `^[A-Za-z0-9_-]{3,32}$`, case-sensitive.
- Reject alias creation with 409 when the alias is already in use as an existing code.
- Reject alias creation with 409 when the alias matches a configurable reserved-words list, defaulting to `api`, `h2-console`, `actuator`, `error`, `favicon.ico`.
- Add a new configuration property for the reserved-alias list and one for the idempotency key TTL (default 24 hours), under `app.shortener.*`.
- Add an `IdempotencyKey` persistence model (key, body fingerprint, stored response status/body, created-at timestamp) with an additive schema change only.
- Process the `Idempotency-Key` request header on the create-link endpoint:
  - Key present and unexpired, fingerprint matches → replay the original stored response verbatim (same status, same body).
  - Key present and unexpired, fingerprint differs → 409 Conflict.
  - Key absent, or present but expired per timestamp comparison at lookup time → treat as a new creation attempt.
- Persist the idempotency key record only on successful creation, in the same transaction as the link insert; never on failure.
- Map new failure modes (invalid alias format, alias taken, alias reserved, idempotency fingerprint mismatch) to `ProblemDetail` via the existing `@RestControllerAdvice` exception-handling mechanism.
- Leave capability 1 (random code generation, redirect resolution) behaviorally unchanged when no alias or idempotency key is supplied.

## Open Questions
NONE

## Assumptions
- The `Idempotency-Key` header is optional; when absent, creation proceeds exactly as in capability 1 with no deduplication logic invoked. This doesn't change the API surface for existing callers.
- An alias that fails format validation (`^[A-Za-z0-9_-]{3,32}$`) returns `400 Bad Request` via standard bean validation, consistent with how other field validation already in the system is reported, while alias-taken and alias-reserved remain `409 Conflict` as explicitly settled. This distinction is a natural application of the existing validation pattern, not a new contract decision.
- The body fingerprint is computed over a canonical JSON serialization of the request (stable key ordering, no insignificant whitespace) so that semantically identical bodies hash identically; the specific canonicalization utility is an implementation detail that doesn't affect observable behavior.
- The idempotency key value itself is accepted as any non-blank string with no imposed internal format (e.g., not required to be a UUID); this avoids adding a new validation rule the request didn't ask for.
- Idempotency keys are stored and looked up globally, not scoped to a caller identity, since no authentication/caller-identity concept exists anywhere in the system yet.
- Concurrent duplicate requests carrying the same `Idempotency-Key` are guarded by a unique database constraint on the key column; the request that loses the race receives a 409 and can be retried, since true exactly-once semantics under concurrency requires a storage-level guard rather than application logic alone.
- The reserved-alias list and idempotency TTL are added as new `@ConfigurationProperties` fields since neither exists among the currently documented keys; this is additive configuration, not a change to any existing key's meaning.

## Acceptance Criteria
- Creating a link with an unused, pattern-valid alias succeeds with `201 Created`, and the resulting short code equals the supplied alias exactly (case preserved).
- Creating a link with an alias already bound to an existing link returns `409 Conflict` as a `ProblemDetail`, and no new link row is created.
- Creating a link with an alias on the reserved list (`api`, `h2-console`, `actuator`, `error`, `favicon.ico`, or any configured addition) returns `409 Conflict`, independent of whether that value happens to already exist as a code.
- Creating a link with an alias not matching `^[A-Za-z0-9_-]{3,32}$` returns `400 Bad Request`.
- Creating a link without an alias still auto-generates a code exactly as in capability 1, unaffected by this change.
- A creation request with a new `Idempotency-Key` and no prior record creates the link, persists an idempotency record (key, fingerprint, response) in the same transaction, and returns `201 Created`.
- A repeat request with the same `Idempotency-Key` and an identical normalized body, made within the TTL window, returns the identical `201` status and identical body as the original call, and does not create a second link.
- A repeat request with the same `Idempotency-Key` but a different normalized body, made within the TTL window, returns `409 Conflict`, and no new link is created.
- A repeat request with the same `Idempotency-Key` made after the TTL window has elapsed (default 24h) is treated as a brand-new creation attempt, able to succeed or fail independently of the earlier one.
- A creation attempt that fails (alias taken, alias reserved, or invalid format) under a given `Idempotency-Key` leaves no idempotency record; a subsequent retry with the same key and a corrected body creates exactly one link and returns `201 Created`.
- The idempotency TTL and the reserved-alias list are each configurable via `application.yml` and take effect without code changes.
- All new persistence additions (idempotency key table) are purely additive — no existing column or table definition is altered — consistent with `ddl-auto: update`.
- Concurrent requests sharing the same `Idempotency-Key` and body result in exactly one created link; the losing concurrent request receives a deterministic error response rather than a duplicate link.