## Feature Documentation

This change extends short link creation (`POST /api/v1/links`) with two independent, composable capabilities:

**Caller-supplied aliases.** You may optionally provide your own short code instead of letting the service generate one. Send `alias` in the request body. An alias must be 3–32 characters of letters, digits, underscore, or hyphen. If you omit `alias`, the service generates a random code exactly as before. An alias that is already in use, or that matches a reserved word, is rejected — it is never silently replaced with a generated code.

**Idempotent retries.** You may send an `Idempotency-Key` header with any non-blank value on a creation request. If you retry the exact same request body with the same key, you get back the identical `201 Created` response from the original successful attempt — no new link is created, and there is nothing in the response that tells you it was a replay (same status, same body, by design). If you reuse the key with a **different** body, the retry is rejected. If your first attempt failed (bad alias, reserved alias, alias taken, invalid body), no record of that attempt is kept under the key — retrying, whether you fixed the request or not, is a fresh attempt that may succeed and create exactly one link.

Idempotency protection expires after a configurable TTL (default 24 hours); a retry after the key has expired is also treated as a fresh attempt.

## API Reference

| Method | Path | Success Response | Error Responses |
| --- | --- | --- | --- |
| `POST` | `/api/v1/links` | `201 Created` — `ShortLinkResponse` body: `code`, `shortUrl`, `longUrl`, `createdAt` | `400` — request body failed validation (`longUrl` blank/not an `http(s)` URL, or `alias` present but not matching `^[A-Za-z0-9_-]{3,32}$`), `ProblemDetail` naming the offending field(s); `409` — `alias` is on the reserved-words list; `409` — `alias` is already bound to an existing link; `409` — `Idempotency-Key` reused with a different request body; `409` — concurrent request won a race on the same alias or idempotency key (generic conflict message, no internal detail); `503` — a random code could not be generated within the configured attempt limit (only when no `alias` is supplied) |

**Request body** (`CreateShortLinkRequest`):

| Field | Type | Required | Notes |
| --- | --- | --- | --- |
| `longUrl` | `string` | yes | Must match `^https?://\S+$`. |
| `alias` | `string` | no | 3–32 chars, `[A-Za-z0-9_-]`. Omit to get a generated code. No implicit default substitution — a present-but-invalid alias is a `400`, not silently ignored. |

**Request header:** `Idempotency-Key` (optional, any non-blank string). Not validated for format; only checked for blankness.

**Response body** (`ShortLinkResponse`): `code`, `shortUrl`, `longUrl`, `createdAt`. Identical on a successful idempotent replay as on the original creation — there is no field or header indicating replay.

This endpoint replaces/extends the single-argument creation path from the previous capability; no existing field was removed or renamed, and no status code for an existing success/error case changed.

## Operational Notes

**Configuration keys** (under `app.shortener.*`, all optional with defaults — no `application.yml` change is required to deploy this):

| Key | Default | Meaning |
| --- | --- | --- |
| `app.shortener.reserved-aliases` | `api,h2-console,actuator,error,favicon.ico` | Aliases that are always rejected with `409`, regardless of availability. |
| `app.shortener.idempotency-key-ttl` | `24h` | Age at which an idempotency key record stops being honored for replay; a retry past this window is re-validated and re-created as a new link under the same key. |

**Schema.** One new table, `idempotency_key` (`id`, `key_value` unique-indexed, `fingerprint`, `short_link_id`, `created_at`). Purely additive; created automatically by `ddl-auto: update` on startup. No deployment step beyond the normal restart is required.

**Concurrency.** Alias-taken and idempotency-key-reuse checks run in-application before insert, but the database's unique index is the actual guard. A losing concurrent request on the same alias or key surfaces as `409` via a generic `DataIntegrityViolationException` handler — the caller sees "The request conflicts with an existing resource. Please retry with a different value." with no indication of which constraint fired. On-call note: any *other* future unique constraint added to the schema will also surface as `409` under this same handler, not `500`, unless narrowed later.

**In-memory persistence.** The database is in-memory H2. A service restart clears both `short_link` and `idempotency_key`. After a restart, a retried request with a previously-successful idempotency key is treated as brand new and will create a new link (and, if it used an alias, may now succeed or fail differently depending on what else has been created since restart).

**Unbounded growth.** There is no scheduled purge of expired `idempotency_key` rows. The table grows for the life of the process; this is accepted for now but is a retention concern to revisit if the service runs long enough for it to matter.

**No rate limiting or caching introduced by this change.** This change does not touch the redirect hot path or any rate limiter; those are out of scope here.

**Failure semantics.** Only a successful creation writes an idempotency record, in the same transaction as the link insert. A failed attempt (validation error, reserved/taken alias) leaves no record under the key — a retry, whether or not the body was corrected, is fully re-validated and can succeed, creating exactly one link.

## Changelog

- Added an optional `alias` field to link creation (`POST /api/v1/links`), letting callers choose their own short code; invalid format is `400`, a taken or reserved alias is `409`.
- Added support for an `Idempotency-Key` request header on link creation: a retry with the same key and body returns the original `201` response unchanged; a retry with the same key and a different body is rejected with `409`.
- Added configuration keys `app.shortener.reserved-aliases` (default `api,h2-console,actuator,error,favicon.ico`) and `app.shortener.idempotency-key-ttl` (default `24h`).
- Added a new database table, `idempotency_key` (additive, no existing table changed).
- Added a generic `409` mapping for unique-constraint violations (`DataIntegrityViolationException`) to the existing error-handling layer.

## Open Questions

NONE