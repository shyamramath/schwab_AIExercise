## Normalized Problem Statement

Extend the existing short-link creation flow with two independent capabilities: (1) allow a caller to supply their own alias in place of a generated code, validating it against a fixed character set, length range, and a configurable reserved-word list, and rejecting it with 409 when already taken or reserved, or 400 when malformed; and (2) make the creation endpoint safe to retry by accepting an optional `Idempotency-Key` header, returning the originally created link verbatim on an exact replay (same key, same normalised request body), returning 409 on a replay with a mismatched body, and treating the key as expired — i.e. as a fresh request — once a configurable TTL (default-documented, independent of and unrelated to link expiry) has elapsed since first use. Both capabilities build on the existing `ShortLink` entity and creation service without modifying the existing `code` column or any already-resolvable code's behaviour.

## Scope

- New/extended request DTO for link creation carrying an optional `alias` field, with Jakarta Validation annotations enforcing `[A-Za-z0-9_-]{3,32}`.
- Service-level checks, executed after DTO validation passes: alias-not-reserved (config-driven list under `app.shortener`) and alias-not-already-taken, both producing 409 via the existing `ProblemDetail` exception-advice mechanism.
- Persisting a caller-supplied alias into the existing `ShortLink.code` column exactly as supplied (case-sensitive, no transformation), subject to the same uniqueness guarantee as generated codes.
- A new configuration property under `app.shortener` holding the reserved-alias list (seeded at minimum with `api`, `h2-console`, `actuator`, `error`, `favicon.ico`).
- A new idempotency mechanism for the creation endpoint:
  - Accept an optional `Idempotency-Key` request header.
  - On first use of a key, persist the key, a SHA-256 fingerprint of the normalised request body, and a reference to the created link.
  - On replay within the TTL with a matching fingerprint, return the original link's creation response unchanged (no new row, no new link created).
  - On replay within the TTL with a mismatched fingerprint, return 409 Conflict via `ProblemDetail`.
  - On replay after the TTL has elapsed, treat the request as fresh (no conflict, ordinary creation/alias rules apply; the key may be reused and re-bound).
- A new configuration property under `app.shortener` for the idempotency-key TTL (hours), with a stated default.
- A new JPA entity/table for idempotency records, added additively (no change to existing tables/columns).
- A mechanism — documented, and implemented with what Spring Boot already provides (no new dependency) — for bounding growth of the idempotency table given its TTL, since nothing in the system currently runs scheduled work.
- Exception types and `@RestControllerAdvice` entries for: malformed alias (400, already covered by existing validation-to-400 mapping), alias taken (409), alias reserved (409), idempotency fingerprint mismatch (409).

Explicitly **not** in scope: short-link expiry (a separate, later capability), click analytics, rate limiting, caching of the redirect path.

## Open Questions

NONE

## Assumptions

- **Idempotency-Key header is optional.** Its absence means the request is processed as ordinary, non-idempotent creation with no dedup bookkeeping — this is standard behaviour for this pattern and doesn't change the API surface for callers who don't use it.
- **A successful replay returns the same HTTP response as the original creation** (status code, body, `Location` header) rather than a different status such as 200 — this matches the prevailing convention (Stripe, IETF idempotency-key draft: serve the cached response verbatim) and keeps client-side handling uniform.
- **The idempotency key is recorded only once the original request has succeeded.** A request that fails validation or hits a 409 (e.g. alias taken) does not consume the key, so a corrected retry with the same key is treated as a first use, not a conflict. This matches the reviewer's framing that only a body change on an already-successful key is a client bug.
- **Fingerprint normalisation** is computed over the validated DTO's significant fields (target URL, alias if present) in a fixed, deterministic order before SHA-256 hashing — sufficient to detect a materially different payload without needing byte-for-byte request equality.
- **Concurrent duplicate use of the same idempotency key** is resolved by a unique DB constraint on the key column; a losing concurrent insert is mapped to the same conflict-handling path as a genuine fingerprint mismatch. This is an implementation detail with no externally observable difference from the documented behaviour.
- **Expired-key cleanup** is handled by a lightweight `@Scheduled` purge task (new `@EnableScheduling` on the application, no new dependency) running at a fixed interval, deleting idempotency rows older than the configured TTL; until it runs, expired-but-unpurged rows are still correctly treated as expired by the lookup logic (expiry is checked by timestamp comparison, not by row absence). This is an internal operational choice, not a client-visible contract change.
- **Config property names** (e.g. `app.shortener.idempotency-ttl-hours`, `app.shortener.reserved-aliases`) are chosen by the implementing run under the existing `app.shortener` namespace; exact naming does not change behaviour and is safe to settle without a human decision.

## Acceptance Criteria

- `POST` create with a valid alias (`[A-Za-z0-9_-]`, 3–32 chars) persists a `ShortLink` whose code equals the supplied alias exactly, case preserved.
- `POST` create with an alias containing a disallowed character, or outside 3–32 length, returns `400` with a `ProblemDetail` body, and no row is persisted.
- `POST` create with an alias equal to an existing code (generated or alias) returns `409 Conflict` with a `ProblemDetail` body, and no row is persisted.
- `POST` create with an alias matching an entry in the configured reserved-alias list returns `409 Conflict`, and no row is persisted.
- `POST` create with no alias continues to use generated-code assignment unchanged (no regression to existing core capability).
- `POST` create with a new `Idempotency-Key` header creates exactly one link and persists one idempotency record linking the key, its body fingerprint, and the created link.
- Repeating the same `POST` with the same `Idempotency-Key` and an identical body (within the TTL) returns the original creation response (same status, body, `Location`) and creates no additional `ShortLink` row.
- Repeating the same `POST` with the same `Idempotency-Key` but a different `alias` and/or target URL (within the TTL) returns `409 Conflict` with a `ProblemDetail` body, and creates no additional `ShortLink` row.
- Repeating the same `POST` with the same `Idempotency-Key` after the configured TTL has elapsed is processed as a fresh creation (new link created if the body is otherwise valid; no conflict raised purely due to key reuse).
- The TTL value is read from a new `app.shortener` configuration key, not hardcoded, and changing it in `application.yml` changes observed expiry behaviour in a test.
- The reserved-alias list is read from a new `app.shortener` configuration key, not hardcoded, and adding an entry in `application.yml` causes that alias to be rejected with `409`.
- No existing `ShortLink` column is widened or altered; the idempotency table is a new, additive table compatible with `ddl-auto: update`.
- An already-resolvable code (generated or alias-based) from a prior run continues to resolve unchanged — no existing redirect behaviour regresses.