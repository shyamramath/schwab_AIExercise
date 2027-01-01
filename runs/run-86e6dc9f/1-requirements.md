## Normalized Problem Statement
Extend the link-creation endpoint so a caller may supply their own short alias (validated against `^[A-Za-z0-9_-]{3,32}$`, case-sensitive, rejected with 409 if reserved or already in use) in place of server-generated code, and add request-level idempotency via an optional `Idempotency-Key` header so that replaying a creation request with the same key and an identical normalized-body fingerprint returns the original link instead of creating a duplicate, while a replay with a differing body returns 409 Conflict and keys past a configurable TTL (default 24h) are treated as expired at lookup time with no background purge.

## Scope
- Add an optional `alias` field to the link-creation request DTO.
- Validate supplied aliases against `^[A-Za-z0-9_-]{3,32}$`; invalid format → 400 via existing `ProblemDetail` exception mapping.
- Reject reserved aliases (`api`, `h2-console`, `actuator`, `error`, `favicon.ico` by default) with 409; reserved list must be configurable.
- Reject aliases already in use as an existing short code with 409.
- When a valid, available alias is supplied, persist the link using that alias as its short code (same identity column/constraint used by generated codes).
- When no alias is supplied, preserve existing auto-generation behavior.
- Add support for an optional `Idempotency-Key` request header on the create endpoint.
- Compute a SHA-256 fingerprint of the normalized request body and store it alongside the key, a reference to the created link, and a creation timestamp.
- On replay with the same key and matching fingerprint within the TTL window, return the originally created link's representation without creating a new record.
- On replay with the same key and a differing fingerprint within the TTL window, return 409 Conflict.
- On replay with the same key after the TTL window has elapsed, treat the request as new (create a fresh link/idempotency record).
- Make the idempotency TTL window configurable, defaulting to 24 hours.
- Enforce TTL purely via a timestamp comparison at lookup time; no scheduled/background purge job.
- Add any new JPA entity/repository/config needed for idempotency records and reserved-alias/TTL configuration, as additive schema/config only.
- Idempotency handling applies only to the create-link endpoint, not to redirect resolution.

## Open Questions
NONE

## Assumptions
- **Idempotent replay response status/body**: a successful replay returns the same status code and body as the original creation response (i.e., 201 Created with the original link representation), mirroring common idempotency-key patterns (e.g., Stripe). This is safe because the response payload is identical either way and does not change the resource model or error semantics.
- **Normalization for fingerprinting**: "normalised body" means the request JSON is parsed and re-serialized in a canonical form (sorted keys, no insignificant whitespace, trimmed string values) before SHA-256 hashing. This is an internal implementation detail invisible to callers and does not affect the API contract.
- **Validation order**: idempotency-key lookup/fingerprint check is performed before alias validation/uniqueness checks, since a matched, non-expired key short-circuits the request entirely. This ordering is an internal processing detail and doesn't change observable outcomes for either feature in isolation.
- **New configuration keys**: since `application.yml` does not yet define reserved-alias or idempotency-TTL settings, new properties (e.g. `app.shortener.reserved-aliases`, `app.shortener.idempotency-key-ttl-hours`) will be added under the existing `app.shortener` prefix. This is new scope, not a conflicting change, and keeps configuration additive.
- **Idempotency record expiry behavior**: once a key is expired, its old record is either replaced or superseded by a new one tied to the new creation attempt (no dual-row ambiguity), since "no scheduled purge" only precludes background cleanup, not replacement on next write. This does not change the observable contract described in the feature request.
- **Alias uniqueness scope**: aliases share the same identity/uniqueness constraint as generated short codes (one namespace), consistent with the constraint that "the short code is the resource's identity."

## Acceptance Criteria
- `POST` create-link endpoint accepts an optional `alias` field; when present it must match `^[A-Za-z0-9_-]{3,32}$` or the response is `400 Bad Request` with a `ProblemDetail`.
- Supplying a reserved alias (case-sensitive match against the configurable reserved list, default `api`, `h2-console`, `actuator`, `error`, `favicon.ico`) yields `409 Conflict`.
- Supplying an alias that already exists as a short code yields `409 Conflict`.
- Supplying a valid, unused alias creates a link resolvable at that exact alias (case-sensitive), and the alias becomes permanently bound per the existing no-repurposing constraint.
- Omitting `alias` preserves prior auto-generation behavior and response shape unchanged from the core capability.
- Sending a request with a new `Idempotency-Key` header creates the link and records the key, its body fingerprint, and a timestamp.
- Repeating the same `Idempotency-Key` with the same body within the configured TTL (default 24h) returns the original link's representation and status, with no new row created (verified by unchanged row count in persistence).
- Repeating the same `Idempotency-Key` with a different body within the TTL returns `409 Conflict` and no new link is created.
- Repeating the same `Idempotency-Key` after the TTL has elapsed is treated as a fresh request and creates a new link (and a new/refreshed idempotency record).
- No scheduled job or timer exists for idempotency-key cleanup; expiry is determined solely by comparing the stored timestamp + configured TTL against the current time at lookup.
- The idempotency mechanism applies only to the create endpoint; the redirect/resolve endpoint behavior and performance characteristics are unaffected.
- All previously existing (core) functionality — auto-generated code creation and redirect resolution — continues to work unchanged for requests without `alias` or `Idempotency-Key`.
- Schema changes required for idempotency records and alias support are additive and compatible with `ddl-auto: update`.