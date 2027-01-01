## Normalized Problem Statement
Extend the link-creation flow with two orthogonal behaviors: (1) accept an optional caller-supplied alias as the short code, validated against a fixed pattern and a configurable reserved-word list, rejecting collisions and reserved values with 409; and (2) make the creation endpoint idempotent via an optional `Idempotency-Key` header, so that a retried request with an unchanged, normalized-and-hashed body returns the original link without creating a duplicate, a retried request with a changed body returns 409, and a key older than a configurable TTL (default 24h) is treated as unseen. Both behaviors attach to the existing link-creation endpoint and require additive persistence (new columns/table) without touching the semantics of codes already resolving.

## Scope
- Accept an optional `alias` field on the link-creation request DTO; when present, use it verbatim as the short code instead of generating one.
- Validate alias against `^[A-Za-z0-9_-]{3,32}$`, case-sensitive, fitting the existing 32-char code column.
- Reject alias creation with 409 when the alias is already in use by an existing link.
- Reject alias creation with 409 when the alias case-sensitively matches an entry in a configurable reserved-word list (defaulting to `api`, `h2-console`, `actuator`, `error`, `favicon.ico`), checked before any persistence lookup.
- Accept an optional `Idempotency-Key` request header on the creation endpoint.
- Compute a SHA-256 fingerprint of the normalized request body and persist it alongside the key and a reference to the created link.
- On a repeat request with the same key and matching fingerprint within the configurable TTL (default 24h), return the originally created link instead of creating a new one.
- On a repeat request with the same key and a differing fingerprint within the TTL, return 409 Conflict without creating a new link.
- On a repeat request with the same key after the TTL has elapsed, treat it as a new, unseen request.
- Add new domain exceptions (alias taken, reserved alias, idempotency conflict) mapped to `ProblemDetail` via the existing/extended `@RestControllerAdvice`.
- Additive schema changes only (new table and/or nullable columns) compatible with `ddl-auto: update`.
- New `@ConfigurationProperties` for the reserved-alias list and the idempotency key TTL, bound under `app.*`.

## Open Questions
- Q: On a successful idempotent replay (matching key + fingerprint), should the response carry the same HTTP status as the original creation (e.g. `201 Created`) or a different status to signal a replay (e.g. `200 OK`)?
  WHY: This is an observable part of the API contract; it determines the exact status code the controller returns and what any client/integration test must assert, and changing it later would be a breaking contract change.

## Assumptions
- The normalization applied before fingerprinting is: parse the JSON body, trim string fields, and serialize with a fixed, deterministic key order (no other semantic canonicalization, e.g. URL normalization). This is safe because the request only mandates "a fingerprint of the normalised body" without prescribing the exact rule, and any reasonable deterministic normalization satisfies "same body → same fingerprint."
- Idempotency-Key values are opaque, unconstrained-format strings (stored as a bounded-length column, e.g. 255 chars); no required format or length is specified, and any API consumer can supply any non-empty header value.
- Idempotency-Key uniqueness is global (not scoped per caller/client), since no caller-identity mechanism exists yet in this codebase (rate limiting / caller identification is a later capability).
- The idempotency record stores a reference (short code / foreign key) to the created link plus the key, fingerprint, and creation timestamp, rather than a full serialized copy of the response body; the response on replay is reconstructed from the link entity exactly as a fresh creation would produce.
- New configuration properties are named `app.shortener.reserved-aliases` (list, default `[api, h2-console, actuator, error, favicon.ico]`) and `app.idempotency.key-ttl-hours` (default `24`); these are additions to `application.yml`, not replacements of existing keys.
- Alias format violations (regex mismatch) are treated as standard request validation failures and mapped to `400 Bad Request`, consistent with existing Bean Validation / ProblemDetail conventions, since the request only specifies the 409 cases explicitly (taken/reserved).

## Acceptance Criteria
- Creating a link with a valid, unused, non-reserved alias succeeds and the alias is stored as-is as the short code.
- Creating a link with an alias that violates the regex returns `400` with a `ProblemDetail` body.
- Creating a link with an alias already assigned to another link returns `409` with a `ProblemDetail` body, and no new row is written.
- Creating a link with an alias matching any entry in the reserved list (case-sensitive) returns `409` with a `ProblemDetail` body, and no repository lookup for alias collision is required to occur first.
- Creating a link without an alias continues to use the existing code-generation path, unaffected by this change.
- Sending the same `Idempotency-Key` twice with an identical normalized body within the TTL returns the original link's data and does not create a second row in the link table.
- Sending the same `Idempotency-Key` twice with a differing normalized body within the TTL returns `409` with a `ProblemDetail` body and does not create a new link.
- Sending the same `Idempotency-Key` again after the configured TTL has elapsed creates a new link and a new idempotency record, independent of the expired one.
- Idempotency bookkeeping and alias support are implemented via additive schema changes only; existing link rows and already-resolving codes are unaffected.
- The reserved-alias list and idempotency TTL are each configurable via `application.yml` and take effect without code changes when overridden.
- All new failure modes (alias taken, reserved alias, idempotency conflict) are covered by tests asserting the documented status code and a `ProblemDetail` response shape.