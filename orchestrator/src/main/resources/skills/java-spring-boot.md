# Skill: Java 21 / Spring Boot 3

## Layering
- Three layers, one direction: controller → service → repository. A controller never touches a
  repository, and a repository never calls a service.
- Controllers do HTTP only: bind, validate, delegate, map the result to a status code. No business
  logic, no conditionals over domain state, no transactions.
- Services own behaviour and transaction boundaries. Business rules live here, not in entities,
  controllers, or repositories.
- Repositories are Spring Data interfaces. Prefer derived query methods; use `@Query` only when a
  derived name would be unreadable or the query cannot be expressed.

## Dependency injection
- Constructor injection only. Fields are `private final`, assigned in a single constructor.
- Never use `@Autowired` on a field or setter. A class with one constructor needs no annotation.
- Never use field injection to break a cycle — a cycle means the layering is wrong; fix the design.

## Transactions
- Annotate service methods that write with `@Transactional`
  (`org.springframework.transaction.annotation.Transactional`).
- Read-only service methods that span multiple reads use `@Transactional(readOnly = true)`.
- Never put `@Transactional` on a controller or a private method — Spring's proxying makes the
  latter a no-op, which is a silent bug.
- Keep the transaction tight: no remote calls or long computation inside one.
- **Never catch a `DataIntegrityViolationException` and retry inside the same transaction.** Spring
  has already marked that transaction rollback-only, so the retry's commit fails with
  `UnexpectedRollbackException` even when it wrote a valid row. If an insert may lose a
  unique-constraint race and you intend to retry, each attempt must run in its own transaction -
  delegate to a separate bean annotated `@Transactional(propagation = Propagation.REQUIRES_NEW)`,
  so the call crosses a Spring proxy rather than being a self-invocation, which would not start a
  new transaction at all. If you do not intend to retry, let the exception propagate and say so
  rather than catching it to no effect.

## Configuration
- Bind configuration with `@ConfigurationProperties` on a record, not scattered `@Value` fields.
- Every property needs a default or an explicit validation failure. A missing property must not
  surface as a `NullPointerException` at first use.
- Configuration is injected like any other dependency; never read the `Environment` directly.

## Caching
- Cache on the read path with `@Cacheable`; every write path that could invalidate it must
  `@CacheEvict`. A write that forgets to evict is a stale-read bug.
- Keep reads and writes for one cache region inside a single class, so eviction cannot be
  forgotten by a caller elsewhere.
- Never cache something whose staleness changes behaviour (authorization, expiry checks) without
  an explicit TTL.

## Error handling
- Throw domain exceptions from services (`ShortUrlNotFoundException`), not
  `ResponseStatusException` — services must not know about HTTP.
- Map exceptions to responses in one `@RestControllerAdvice`, returning `ProblemDetail`.
- Never catch an exception only to log and rethrow it unchanged, and never catch `Exception`
  broadly to "be safe" — that hides the failures you need to see.

## Startup
- Validate assumptions at startup, not on first request. A misconfiguration should prevent the
  application from starting, with a message naming what is missing.
