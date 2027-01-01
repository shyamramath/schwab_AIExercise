## Feature Documentation

This release adds core URL shortening to `urlshortener`: callers submit a long URL and receive a short code that redirects to it.

- Submit a long `http://` or `https://` URL and receive a generated short code, a fully-qualified short URL, and a creation timestamp.
- Visiting the short URL (`GET /{code}`) issues an HTTP `302` redirect to the original long URL.
- Short codes are random base62 strings of length `app.shortener.code-length` (default `7`), generated server-side — callers cannot choose their own code in this release.
- Once a code resolves, it keeps resolving: codes are never reused or reassigned.
- There is no update or delete operation for short links in this release.

## API Reference

| Method | Path | Success Response | Error Responses |
| --- | --- | --- | --- |
| `POST` | `/api/v1/links` | `201 Created` — body: `ShortLinkResponse` (`code`, `shortUrl`, `longUrl`, `createdAt`) | `400` — `longUrl` missing, blank, or not a valid `http(s)://` URL (`ProblemDetail`, field errors named); `503` — a unique code could not be generated after `app.shortener.code-generation-max-attempts` attempts (`ProblemDetail`) |
| `GET` | `/{code}` | `302 Found` — empty body, `Location` header set to the stored long URL | `404` — no short link exists for `code` (`ProblemDetail`) |

### Request body — `POST /api/v1/links`

| Field | Type | Required | Validation |
| --- | --- | --- | --- |
| `longUrl` | string | yes | Must match `^https?://\S+$`. No implicit default — omitting or blanking it is a `400`. |

### Response body — `ShortLinkResponse`

| Field | Type | Notes |
| --- | --- | --- |
| `code` | string | The generated short code, length `app.shortener.code-length`. |
| `shortUrl` | string | `app.shortener.base-url` + `/` + `code`. |
| `longUrl` | string | Echo of the submitted long URL. |
| `createdAt` | ISO-8601 instant | Server time of creation. |

Not documented: this operation is **not idempotent** in this release — calling `POST /api/v1/links` twice with the same `longUrl` creates two distinct short links with two distinct codes. There is no `Idempotency-Key` support yet.

## Operational Notes

**Configuration keys** (all under `app.shortener`, bound by `ShortenerProperties`, validated at startup — the application fails to start, not fails on first request, if any is missing or invalid):

| Key | Default (from seeded `application.yml`) | Notes |
| --- | --- | --- |
| `app.shortener.base-url` | `http://localhost:8080` | Used verbatim as a prefix for `shortUrl`; no trailing-slash normalization is performed. |
| `app.shortener.code-length` | `7` | Length of generated codes, base62 alphabet (62 characters). |
| `app.shortener.code-generation-max-attempts` | `5` | Number of random-candidate retries before `createShortLink` fails with `503`. |

**Persistence**: In-memory H2 with `ddl-auto: update`. Restarting the application discards all short links — there is no durable storage in this release. The `short_link` table is created automatically on first startup; no manual migration step is required.

**Deployment**: No deployment or configuration change is needed beyond the already-seeded `application.yml`. This is a net-new table add (additive schema), safe under `ddl-auto: update`.

**Collision handling**: Code uniqueness is checked via `existsByCode` before insert, but the check-then-insert is not atomic. Under concurrent requests, two callers could pass the existence check for the same candidate before either commits. The database's unique constraint on `code` is the actual safety net in that race, but this release does **not** catch the resulting `DataIntegrityViolationException` and retry — a genuine collision under concurrency surfaces as an unhandled `500` rather than a clean retry or a `409`. Given code length 7 (62^7 ≈ 3.5×10¹² possibilities), this is expected to be rare at low concurrency but is a known gap, not a guarantee.

**Redirect hot path**: `GET /{code}` performs one read-only repository query (`findByCode`) per request and returns `302`. No caching is implemented in this release — every redirect hits the database.

**Rate limiting**: Not implemented in this release. `app.rate-limit.*` keys exist in configuration but nothing in this code change reads them.

**On-call signals**:
- `404` on `GET /{code}` means the code was never issued (there is no "soft delete" or expiry yet — a `404` always means "never existed").
- `503` on `POST /api/v1/links` means code space exhaustion/collision pressure under `code-generation-max-attempts` — check request volume and consider raising `code-length` or `code-generation-max-attempts`.
- `400` on `POST /api/v1/links` means the request body failed validation; the `ProblemDetail.detail` names the offending field.
- An unhandled `500` on `POST /api/v1/links` under concurrent load is consistent with the known check-then-insert collision race described above, not a general-purpose failure signal.

## Changelog

- Added `POST /api/v1/links` to create a short link from a long URL, returning the generated code, short URL, long URL, and creation time.
- Added `GET /{code}` to redirect a short code to its original long URL with `302 Found`.
- Added validation on `longUrl`: must be non-blank and a valid `http(s)://` URL, surfaced as `400` with field-level detail.
- Added `404` response when resolving an unknown code.
- Added `503` response when a unique short code cannot be generated within `app.shortener.code-generation-max-attempts` attempts.

## Open Questions

NONE