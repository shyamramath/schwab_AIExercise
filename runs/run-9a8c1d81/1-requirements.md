## Normalized Problem Statement
Implement the foundational URL-shortening capability of `urlshortener`: a REST endpoint that accepts a long URL, persists it with a newly generated unique short code, and returns the resulting short link; and a redirect endpoint that, given a short code, looks up the associated long URL and issues an HTTP redirect to it (or a structured 404 if the code is unknown). This includes the Spring Boot application entry point, the JPA entity and repository backing the short-link records, the code-generation and resolution service logic, request/response DTOs with validation, and a global exception-to-`ProblemDetail` mapping layer, all under the prescribed package layout, plus unit/integration tests proving the create-then-redirect round trip and the error paths.

## Scope
- `@SpringBootApplication` entry point class for the module.
- `model`: a JPA entity representing a short link (generated id, unique short code, target long URL, creation timestamp).
- `repository`: Spring Data JPA repository for the short-link entity, with a lookup-by-code method.
- `service`: 
  - code generation (random, base62-style, length driven by `app.shortener.code-length`, retried up to `app.shortener.code-generation-max-attempts` on collision).
  - create-link logic (validate input, generate/assign code, persist).
  - resolve-link logic (lookup by code, return target URL or signal not-found).
- `dto`: request record for link creation (long URL, Bean Validation constraints) and response record (code, full short URL, original long URL, created timestamp).
- `controller`:
  - `POST /api/v1/links` — create a short link, returns 201 with the response DTO.
  - `GET /{code}` — redirect to the long URL (302) or propagate a not-found exception.
- `exception`: domain exceptions (e.g. invalid URL, code not found, code-generation exhaustion) plus a `@RestControllerAdvice` translating them into RFC 7807 `ProblemDetail` responses with correct HTTP status codes.
- Tests: unit tests for the service (code generation/retry, resolution), and Spring Boot slice/integration tests covering create→redirect happy path, invalid-URL rejection, and redirect-for-unknown-code.
- Binding to existing `app.shortener.*` configuration keys for base URL, code length, and max generation attempts.

## Open Questions
NONE

## Assumptions
- **Code alphabet and uniqueness**: short codes are generated from a base62 alphabet (`[A-Za-z0-9]`), length taken from `app.shortener.code-length`; generation retries on DB collision up to `app.shortener.code-generation-max-attempts`, then raises a `CodeGenerationException` mapped to HTTP 500. Safe because the config keys already exist and prescribe exactly these knobs.
- **No deduplication on repeated long URLs**: each creation request produces a new row and a new code, even if the same long URL was submitted before. Safe because idempotency/dedup behavior is explicitly scoped to capability 2 (Idempotency-Key) in the roadmap, so core must not pre-empt that semantics.
- **Redirect status code**: `GET /{code}` issues HTTP 302 (Found), not 301. Safe and necessary because 301 responses are cached by browsers/clients and would bypass the server on subsequent visits, which would silently undermine the click-analytics capability planned later (capability 4); 302 keeps every visit observable.
- **Long URL validation**: the request DTO requires a non-blank, syntactically valid absolute URL with an `http` or `https` scheme, enforced via Bean Validation (`@NotBlank` + a URL pattern/constraint), with a reasonable max length (2048 chars) to bound storage. Safe because no external contract for the accepted URL format exists yet, and this is a conventional, reversible default.
- **Entity design is additive-friendly**: the `short_link` table starts with `id`, `code` (unique, indexed), `long_url`, `created_at`, leaving room for future nullable columns (alias, expiry, click count) via `ddl-auto: update` without breaking existing rows. Safe because the constraints explicitly require additive schema evolution.
- **Response shape**: creation returns `{ code, shortUrl, longUrl, createdAt }` where `shortUrl` is `app.shortener.base-url` + `/` + `code`. Safe as a minimal, self-consistent contract with no existing consumer to conflict with.
- **Error mapping**: `UrlNotFoundException` → 404, invalid input (constraint violations) → 400, `CodeGenerationException` → 500, all rendered as `ProblemDetail` via a single `@RestControllerAdvice`. Safe, standard Spring Boot 3 practice matching the prescribed `exception` package role.

## Acceptance Criteria
- `POST /api/v1/links` with a valid `longUrl` returns HTTP 201 and a body containing a generated `code`, a `shortUrl` prefixed with `app.shortener.base-url`, the original `longUrl`, and a `createdAt` timestamp.
- `POST /api/v1/links` with a missing, blank, or malformed `longUrl` returns HTTP 400 with a `ProblemDetail` body describing the validation failure.
- `GET /{code}` for a code returned by a prior successful creation responds with HTTP 302 and a `Location` header equal to the original long URL.
- `GET /{code}` for a code that was never created responds with HTTP 404 and a `ProblemDetail` body.
- Two successive `POST /api/v1/links` calls with the same `longUrl` produce two different codes, each independently resolvable.
- Generated codes have the length configured by `app.shortener.code-length` and consist only of alphanumeric characters.
- If code generation collides repeatedly beyond `app.shortener.code-generation-max-attempts`, the service surfaces a distinguishable error (HTTP 500 `ProblemDetail`) rather than persisting a duplicate or corrupt code.
- The application starts successfully with the existing `application.yml` and in-memory H2 datasource, with no additional undocumented configuration keys required.
- Unit tests cover: successful code generation, retry-then-success on simulated collision, exhaustion-of-attempts failure path, and resolution of an existing vs. non-existing code.
- Integration tests cover the full HTTP create → redirect round trip and the 400/404/500 error responses, asserting status codes and `ProblemDetail` fields (`status`, `title`/`detail`).