The target system is **urlshortener**, a Java 21 / Spring Boot 3 service in this repository that
turns long URLs into short codes and resolves them back.

**It is being built from scratch by this pipeline.** Apart from the items listed under "Already
seeded" below, nothing exists yet. Do not assume any class, method, or endpoint is present unless
it appears in the source you were shown — earlier runs' output accumulates, so later runs will see
what earlier ones produced. If you need something that does not exist yet, create it as part of
your change rather than calling into it.

## Already seeded (do not recreate, do not modify)

- `urlshortener/pom.xml` — Maven module of a multi-module reactor, parent `agentic-sdlc-parent`.
  On the build already: `spring-boot-starter-web`, `spring-boot-starter-data-jpa`,
  `spring-boot-starter-validation`, `spring-boot-starter-cache`, `caffeine`, `h2` (runtime),
  `spring-boot-starter-test`. Java 21.
- `urlshortener/src/main/resources/application.yml` — configuration. These keys exist and you may
  bind to them; do not invent others without saying so in Migration Notes:
  - `server.port: 8080`
  - `spring.datasource.*` — in-memory H2, `ddl-auto: update`
  - `app.shortener.base-url: http://localhost:8080`
  - `app.shortener.code-length: 7`
  - `app.shortener.code-generation-max-attempts: 5`
  - `app.rate-limit.capacity`, `.refill-tokens`, `.refill-period-seconds`

Everything else is yours to write, including the `@SpringBootApplication` entry point.

## Target shape

Build into the base package `com.schwab.urlshortener`, under
`urlshortener/src/main/java`, with tests under `urlshortener/src/test/java`:

- `controller` — the REST surface and the redirect handler.
- `service` — behaviour: code generation, resolution, and anything the feature needs.
- `repository` — Spring Data JPA interfaces.
- `model` — JPA entities.
- `dto` — validated Java records for request and response bodies.
- `exception` — domain exceptions plus a `@RestControllerAdvice` mapping them to `ProblemDetail`.
- `config` — `@ConfigurationProperties` records, caching, filters.

## Intended capabilities

Delivered incrementally, one run per capability. Build only what the current request asks for:

1. **Core** — create a short link for a long URL, and resolve a short code back to it by redirect.
2. **Caller-supplied aliases and idempotency** — a custom alias, rejected when already taken, and
   an `Idempotency-Key` header that makes repeat creation safe.
3. **Expiry** — links that stop resolving after a point in time.
4. **Click analytics** — per-link click counts.
5. **Abuse protection** — per-caller rate limiting, and caching on the redirect hot path.

## Constraints

- The short code is the resource's identity. Once a code resolves, it must keep resolving — no
  later change may repurpose or invalidate an existing code.
- The redirect path is the hot path. Keep it cheap: one lookup, cacheable, no write amplification
  beyond what analytics genuinely requires.
- Persistence is in-memory H2 with `ddl-auto: update`, so schema changes must be additive.
