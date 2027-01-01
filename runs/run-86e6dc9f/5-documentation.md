## Feature Documentation

`POST /api/v1/links` now supports two additional capabilities on top of short-link creation:

- **Caller-supplied aliases.** Instead of accepting an auto-generated code, you can request a specific short code by supplying `alias` in the request body. The alias must be 3–32 characters of letters, digits, underscore, or hyphen. Aliases share the same identity space as generated codes: once a code (generated or alias) resolves, it keeps resolving.
- **Idempotent creation.** Sending an `Idempotency-Key` header makes a `POST` safe to retry. If you replay the same key with the same `longUrl`/`alias` body within the configured TTL, you get back the original link instead of a new one. Replaying the same key with a *different* body within the TTL is rejected.

Aliases and idempotency keys are independent of each other — you can use either, both, or neither on a given request.

## API Reference

| Method | Path | Request | Success | Error responses |
| --- | --- | --- | --- | --- |
| `POST` | `/api/v1/links` | Body: `{ "longUrl": string (required, `^https?://\S+$`), "alias": string (optional, `^[A-Za-z0-9_-]{3,32}$`) }`. Header: `Idempotency-Key` (optional, any non-blank string). | `201 Created` with `ShortLinkResponse` (`code`, `shortUrl`, `longUrl`, `createdAt`). On a valid idempotent replay, the **original** link's `ShortLinkResponse` is returned, also as `201`. | `400` — `longUrl` missing/malformed or `alias` fails its pattern (`ProblemDetail` names the offending field). `409` — alias is on the reserved list; alias is already bound to an existing link; `Idempotency-Key` reused within its TTL with a different body; or a concurrent request won the race on the same alias/key (`DataIntegrityViolationException`). `503` — no `alias` was supplied and a unique code could not be generated within `app.shortener.code-generation-max-attempts` attempts. |

Notes on this endpoint:

- `alias` omitted or `null` → a code is auto-generated; the pattern validation does not apply to an absent alias.
- Alias uniqueness and reservation checks use the same `code` column/constraint as generated codes — there is no separate alias namespace.
- `Idempotency-Key` omitted or blank → every request creates a new link; no dedup is attempted.
- This is the only endpoint present in this change. No other routes (e.g. the redirect handler) are included here.

## Operational Notes

**Configuration keys** (prefix `app.shortener`):

| Key | Default | Notes |
| --- | --- | --- |
| `reserved-aliases` | `api, h2-console, actuator, error, favicon.ico` | Case-sensitive exact-match set. Checked in memory, not enforced as a DB constraint — changing this list does not affect previously-created links using a newly-reserved alias; they keep resolving. |
| `idempotency-key-ttl-hours` | `24` | Window during which a replayed `Idempotency-Key` with a matching body returns the original link. After the TTL, the same key is treated as fresh: a new link may be created and the existing `idempotency_key` row for that key is updated in place (not duplicated, not deleted). |

Both keys default safely if absent from `application.yml` — no startup failure, no NPE.

**Idempotency storage and expiry:**

- A new table, `idempotency_key` (columns: `id`, `idempotency_key` unique, `fingerprint`, `short_link_id`, `created_at`), is created additively by `ddl-auto: update`. No existing table or column changes.
- There is no background purge job. Expiry is evaluated only at lookup time (`createdAt + ttl` vs. now), so an expired row lingers in the table until the same key is replayed.
- The fingerprint is a SHA-256 hash over a canonical form of `longUrl` + `alias` only — it does not include caller identity or any header. Two different callers replaying the same `Idempotency-Key` with the same body get the same cached link back. There is no per-caller/tenant namespacing of keys.
- Because H2 is in-memory, the `idempotency_key` table (like all data) is wiped on service restart — a replay after restart is treated as a fresh key.

**Concurrency / races:**

- Two concurrent requests with the same new alias or the same new `Idempotency-Key` are not serialized in application code. The loser fails on the database's unique constraint and receives `409 Conflict` with a generic detail message ("The request conflicts with an existing resource") rather than the original link's representation. Retrying the request (without reusing the same key, for alias conflicts) is the expected caller behavior.
- If an `idempotency_key` row ever references a `short_link_id` that no longer exists (should not happen in normal operation), the request fails with an unhandled `IllegalStateException`, which surfaces to the caller as a generic `500` (it is not mapped to a `ProblemDetail` by `GlobalExceptionHandler`). Treat this as a data-integrity bug if seen in production, not a normal error path.

**Deployment:** No deployment step beyond the normal rollout is required. The schema change is additive and picked up automatically by `ddl-auto: update`. No new configuration is mandatory — defaults apply if `application.yml` is left unchanged.

## Changelog

- `POST /api/v1/links` accepts an optional `alias` field in the request body to request a specific short code instead of an auto-generated one.
- `POST /api/v1/links` accepts an optional `Idempotency-Key` header; replaying the same key with an identical body within 24 hours (configurable) returns the original link instead of creating a duplicate.
- Replaying an `Idempotency-Key` with a different body within the TTL now returns `409 Conflict`.
- Requesting an alias that is reserved (`api`, `h2-console`, `actuator`, `error`, `favicon.ico` by default) or already in use now returns `409 Conflict`.
- Concurrent duplicate submissions (same alias or same idempotency key) now return `409 Conflict` for the losing request instead of an unhandled error.

## Open Questions

NONE