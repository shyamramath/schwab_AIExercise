## Normalized Problem Statement
Implement the core URL-shortening capability of `urlshortener`: a REST endpoint that accepts a long URL, persists it with a newly generated unique short code, and returns the short link; and a redirect endpoint that, given a short code, looks up the corresponding long URL and issues an HTTP redirect to it (or a 404 `ProblemDetail` if the code is unknown). This includes the Spring Boot application entry point, a JPA entity and repository for short links, a code-generation service, request/response DTOs with bean validation, and a global exception handler mapping domain exceptions to `ProblemDetail` responses, all covered by unit and integration tests.

## Scope
- `@SpringBootApplication` entry point class for the module.
- `model.ShortLink` JPA entity: surrogate id, unique `code`, `longUrl`, `createdAt`.
- `repository.ShortLinkRepository` (Spring Data JPA) with a `findByCode` lookup.
- `service` layer:
  - Code generation producing a random, unique code of length `app.shortener.code-length`, retrying collisions up to `app.shortener.code-generation-max-attempts`.
  - Create-link behavior (validate input, generate code, persist, build full short URL using `app.shortener.base-url`).
  - Resolve behavior (lookup by code, return long URL or signal not-found).
- `controller`:
  - `POST /api/v1/links` — accepts a long URL, returns the created short link resource.
  - `GET /{code}` — redirects to the long URL, or 404 if the code does not exist.
- `dto`: validated request record (long URL) and response record (code, short URL, long URL, createdAt).
- `exception`: `ShortLinkNotFoundException`, `CodeGenerationException`, plus a `@RestControllerAdvice` producing RFC 7807 `ProblemDetail` for validation errors, not-found, and generation-exhaustion.
- `config`: `@ConfigurationProperties` record binding `app.shortener.*`.
- Tests: repository/service unit tests, controller slice or full integration tests covering create, redirect, not-found, and validation-failure paths.

Out of scope for this run: custom aliases, idempotency keys, expiry, click analytics, rate limiting, caching.

## Open Questions
NONE

## Assumptions
- Redirect uses HTTP 302 (Found), not 301, since a later capability (expiry) will make resolution of a code conditional over time — a permanent-redirect semantic would be misleading; switching the status later is a one-line change with no API-shape impact.
- The long URL is validated with a standard `http(s)://...` pattern via bean validation (`@NotBlank` + `@Pattern`); malformed input yields a 400 `ProblemDetail`. This is an implementation detail of validation, not a data-model/API change.
- The short code alphabet is base62 (`0-9a-zA-Z`), generated randomly at the length configured by `app.shortener.code-length`; uniqueness is enforced by a DB unique constraint on `code`, with retries bounded by `app.shortener.code-generation-max-attempts` before raising `CodeGenerationException` (mapped to 503).
- No deduplication of repeated submissions: calling the create endpoint twice with the same long URL produces two distinct short codes in this capability; idempotency is explicitly deferred to capability 2 per the roadmap.
- The response DTO includes `createdAt` even though analytics aren't built yet, since it's a natural, low-cost field on the entity and doesn't anticipate any future schema decision beyond simple, additive timestamps.

## Acceptance Criteria
- `POST /api/v1/links` with a valid `{"longUrl": "https://example.com/foo"}` body returns `201 Created` with a body containing a generated `code`, the full `shortUrl` (built from `app.shortener.base-url`), the original `longUrl`, and a `createdAt` timestamp.
- `POST /api/v1/links` with a blank or malformed `longUrl` returns `400` with a `ProblemDetail` body describing the validation failure.
- Each successful `POST` persists a new `ShortLink` row with a unique `code` of length `app.shortener.code-length`; two calls with the same `longUrl` yield two different codes.
- `GET /{code}` for an existing code responds with a `302` redirect whose `Location` header is the stored long URL.
- `GET /{code}` for a non-existent code responds with `404` and a `ProblemDetail` body.
- If code generation exhausts `app.shortener.code-generation-max-attempts` due to collisions, the create endpoint responds with `503` and a `ProblemDetail` body (verified via a test that forces repository collisions, e.g. by pre-seeding codes or mocking the repository).
- The application starts successfully with the existing `application.yml` and H2 in-memory datasource, with schema created via `ddl-auto: update`.
- Test suite includes: service-level unit tests for code generation/collision handling, repository tests for persistence and unique-code lookup, and controller/integration tests covering the create → redirect round trip and the two error paths above.