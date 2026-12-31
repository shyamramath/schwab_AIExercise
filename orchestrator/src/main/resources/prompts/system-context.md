The target system is **urlshortener**, a Java 21 / Spring Boot 3 service in this repository that
turns long URLs into short codes.

Its structure, which every stage should respect:

- `com.schwab.urlshortener.controller` - REST surface (`UrlController`) and the redirect handler
  (`RedirectController`).
- `com.schwab.urlshortener.service` - behaviour: `UrlService` (short-code resolution, custom
  aliases, idempotency, cache eviction), `AnalyticsService` (click counts), `CodeGeneratorService`,
  `RateLimiterService` (token bucket).
- `com.schwab.urlshortener.repository` - Spring Data JPA repositories over an in-memory H2 database.
- `com.schwab.urlshortener.model` - JPA entities; `ShortUrl` is keyed by the short code itself.
- `com.schwab.urlshortener.dto` - validated Java records for request and response bodies.
- `com.schwab.urlshortener.exception` - domain exceptions plus a `GlobalExceptionHandler` that maps
  them to structured error responses.
- `com.schwab.urlshortener.config` - configuration properties, Caffeine caching, rate-limit filter.

Conventions in force:

- Constructor injection, no field injection.
- DTOs are Java records with Jakarta Validation annotations.
- Service methods that write are `@Transactional`; hot reads are `@Cacheable` and writes evict.
- Tests are JUnit 5: Mockito for unit tests, MockMvc for integration tests.
- The build is Maven; `urlshortener` is a module of a multi-module reactor.

Keep changes additive where possible: the short code is the primary key and existing short links
must keep working.
