## Feature Documentation

This change lets a caller turn a long URL into a short code and later resolve that code back to the original URL.

- `POST /api/v1/links` accepts a long URL and returns a generated short code, the full short URL, the original long URL, and the creation timestamp.
- `GET /{code}` redirects (`302 Found`) to the long URL associated with `code`. Once a code resolves, it keeps resolving — codes are never reused or repurposed.
- Short codes are random base62 strings (`app.shortener.code-length` characters long), not sequential or guessable from order of creation.
- This is a create-and-redirect service only in this release: no custom aliases, no expiry, no click counts, and no rate limiting yet.

## API Reference

| Method | Path | Success Response | Error Responses |
| --- | --- | --- | --- |
| `POST` | `/api/v1/links` | `201 Created` — `LinkResponse` body | `400` — request body fails validation (`longUrl` blank, over 2048 characters, or not matching `^https?://.+`); `500` — no unique code found after `app.shortener.code-generation-max-attempts` attempts |
| `GET` | `/{code}` | `302 Found` — `Location` header set to the stored long URL, empty body | `404` — no short link exists for `code` |

**Request body (`POST /api/v1/links`)** — `CreateLinkRequest`:

| Field | Type | Constraints |
| --- | --- | --- |
| `longUrl` | `string` | Required, non-blank, max 2048 characters, must match `^https?://.+` (absolute `http://` or `https://` URL) |

**Response body (`201`)** — `LinkResponse`:

| Field | Type | Notes |
| --- | --- | --- |
| `code` | `string` | The generated short code |
| `shortUrl` | `string` | `app.shortener.base-url` + `/` + `code` |
| `longUrl` | `string` | Echo of the submitted long URL |
| `createdAt` | `string` (ISO-8601 instant) | Server time the link was created |

Notes on behavior not obvious from the signatures:

- `POST /api/v1/links` is **not idempotent**. Submitting the same `longUrl` twice creates two distinct short links with two distinct codes. There is no `Idempotency-Key` support in this release.
- `GET /{code}` is a pure read: it performs one indexed lookup (`findByCode`) and issues the redirect. It does not increment any counter or write any row — analytics are out of scope for this release.
- `POST /api/v1/links` is **not a pure validation-then-write operation under concurrency**: two simultaneous requests can race on the same randomly generated code. The service retries with a fresh candidate when this happens; the caller never sees a `409` for this — either the request eventually succeeds (`201`) or exhausts its attempts (`500`).

## Operational Notes

**Configuration keys used (already seeded, no new keys introduced):**

| Key | Default | Effect |
| --- | --- | --- |
| `app.shortener.base-url` | `http://localhost:8080` | Prefix used to build `shortUrl` in `LinkResponse`. Does not affect how `GET /{code}` is routed. |
| `app.shortener.code-length` | `7` | Length in characters of each generated short code. |
| `app.shortener.code-generation-max-attempts` | `5` | Number of independent, separately-committed attempts to find a code before returning `500`. |

**Failure surfacing:**

- If the code space is exhausted or collisions persist past `app.shortener.code-generation-max-attempts`, the caller sees `500 Internal Server Error` with a `ProblemDetail` titled "Short code generation failed". This is the only way code creation fails outside of request validation.
- Requesting a code that was never created, or that never existed, surfaces as `404 Not Found` with a `ProblemDetail` titled "Short link not found". The response body does not echo the long URL or any internal identifiers.
- Validation failures on `POST /api/v1/links` return `400 Bad Request` with a `ProblemDetail` naming the offending field(s) (currently only `longUrl` can fail).

**Persistence and restart behavior:**

- Storage is in-memory H2 (`ddl-auto: update`). **All short links are lost on application restart.** There is no durability across restarts in this release — do not rely on short codes surviving a redeploy.
- Each code-creation attempt runs in its own `REQUIRES_NEW` transaction (`ShortLinkWriter`), so a collision on one attempt cannot roll back or poison a later attempt in the same request.

**Deployment steps:** None required. No new configuration keys, no schema migration tooling — the `short_link` table is created automatically by Hibernate on first startup against the existing in-memory datasource.

**Caching / rate limiting:** Neither is implemented in this release. Every `GET /{code}` performs a live database lookup. Abuse protection and redirect caching are deferred to a later capability.

## Changelog

- Added `POST /api/v1/links` to create a short link from a long URL, returning the generated code, short URL, long URL, and creation time.
- Added `GET /{code}` to redirect (`302`) to the long URL for a given short code.
- Short codes are random base62 strings of configurable length (`app.shortener.code-length`, default `7`).
- Long URL input is validated: required, non-blank, max 2048 characters, must be an absolute `http://` or `https://` URL.
- Added `short_link` database table (auto-created via `ddl-auto: update`); no migration needed since this is the first release of the module.

## Open Questions

NONE