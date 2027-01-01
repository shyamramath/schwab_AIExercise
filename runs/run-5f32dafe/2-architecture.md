## Impacted Components

- **`dto/CreateShortLinkRequest`** — add an optional `alias` field (`@Pattern(regexp = "^[A-Za-z0-9_-]{3,32}$")`). Bean Validation treats `null` as valid for `@Pattern`, so the field stays optional without a separate `@Size`.
- **`config/ShortenerProperties`** — extend the existing `@ConfigurationProperties(prefix = "app.shortener")` record with two new components, each carrying a `@DefaultValue` so no edit to the seeded `application.yml` is required:
  - `Set<String> reservedAliases` (default `api, h2-console, actuator, error, favicon.ico`)
  - `int idempotencyKeyTtlHours` (default `24`)
  All existing fields (`baseUrl`, `codeLength`, `codeGenerationMaxAttempts`) are untouched.
- **`model/IdempotencyKey`** (new entity) — new additive table, same immutable-after-construction style as `ShortLink`: protected no-arg constructor for JPA, a real constructor for application code.
- **`repository/IdempotencyKeyRepository`** (new) — derived queries: `findByRequestKey`, `deleteByRequestKey`, `deleteByCreatedAtBefore`.
- **`service/ShortLinkService`** — `createShortLink` gains an `idempotencyKey` parameter and now: (a) resolves the code from a caller alias or falls back to `CodeGeneratorService.generateUniqueCode()` as before, (b) when an idempotency key is present, looks up/validates/records it in the same transaction as the link write.
- **`service/CodeGeneratorService`** — unchanged; only invoked when no alias is supplied.
- **`service/IdempotencyKeyCleanupTask`** (new) — `@Scheduled` purge of expired rows, using `ShortenerProperties.idempotencyKeyTtlHours()`.
- **`controller/ShortLinkController`** — `create` accepts `@RequestHeader(value = "Idempotency-Key", required = false)` and passes it through. No business logic added here.
- **`exception/AliasAlreadyTakenException`, `AliasReservedException`, `IdempotencyKeyConflictException`** (new) — domain exceptions, HTTP-agnostic.
- **`exception/GlobalExceptionHandler`** — three additive `@ExceptionHandler` methods mapping the above to `409` `ProblemDetail`. Existing handlers (`ShortLinkNotFoundException`, `CodeGenerationException`, `MethodArgumentNotValidException`) are unchanged.
- **`UrlShortenerApplication`** — add `@EnableScheduling` (no scheduled work exists yet in the system).

## Design

### Alias creation
`ShortLinkService` determines the code before constructing the entity:

```java
private String resolveCode(CreateShortLinkRequest request) {
    if (request.alias() == null || request.alias().isBlank()) {
        return codeGenerator.generateUniqueCode();
    }
    String alias = request.alias();
    if (properties.reservedAliases().contains(alias)) {
        throw new AliasReservedException(alias);
    }
    if (repository.existsByCode(alias)) {
        throw new AliasAlreadyTakenException(alias);
    }
    return alias;
}
```

The `existsByCode` pre-check is an optimization, exactly as `CodeGeneratorService` already documents for generated codes; the unique index `idx_short_link_code` remains the real guarantee. A losing race on `repository.save(...)` (`DataIntegrityViolationException`) is caught **once**, translated to `AliasAlreadyTakenException`, and rethrown — the transaction still rolls back normally, there is no retry and no attempted commit afterward, so this does not fall under the "catch-and-retry" anti-pattern.

### Idempotency
`createShortLink(CreateShortLinkRequest request, String idempotencyKey)` becomes the single `@Transactional` unit of work:

```java
@Transactional
public ShortLinkResponse createShortLink(CreateShortLinkRequest request, String idempotencyKey) {
    if (idempotencyKey == null || idempotencyKey.isBlank()) {
        return toResponse(createAndSaveLink(request));
    }
    String fingerprint = IdempotencyFingerprint.compute(request);
    Optional<IdempotencyKey> existing = idempotencyKeyRepository.findByRequestKey(idempotencyKey);
    if (existing.isPresent() && !isExpired(existing.get())) {
        IdempotencyKey record = existing.get();
        if (!record.getFingerprint().equals(fingerprint)) {
            throw new IdempotencyKeyConflictException(idempotencyKey);
        }
        ShortLink link = repository.findById(record.getShortLinkId())
            .orElseThrow(() -> new IllegalStateException("idempotency record references a missing link"));
        return toResponse(link);
    }
    existing.ifPresent(idempotencyKeyRepository::delete); // expired: re-bindable
    ShortLink link = createAndSaveLink(request);
    try {
        idempotencyKeyRepository.save(
            new IdempotencyKey(idempotencyKey, fingerprint, link.getId(), Instant.now()));
    } catch (DataIntegrityViolationException ex) {
        throw new IdempotencyKeyConflictException(idempotencyKey);
    }
    return toResponse(link);
}
```

`isExpired` compares `Instant.now()` against `record.getCreatedAt().plus(Duration.ofHours(properties.idempotencyKeyTtlHours()))` — expiry is always timestamp-based, never row-absence-based, so an unpurged expired row is still correctly treated as expired.

The key is only ever written **after** the link write succeeds in the same transaction, so a request that fails validation, is alias-reserved, or alias-taken never consumes the key — a corrected retry with the same key is a first use.

`IdempotencyFingerprint.compute(request)` (new small static utility in `service`) concatenates `longUrl` and `alias` (empty string if absent) in fixed order and SHA-256-hashes the UTF-8 bytes, hex-encoded.

### Data model

```java
@Entity
@Table(name = "idempotency_key",
    indexes = @Index(name = "idx_idempotency_request_key", columnList = "request_key", unique = true))
public class IdempotencyKey {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @Column(name = "request_key", nullable = false, unique = true, length = 255) private String requestKey;
    @Column(name = "fingerprint", nullable = false, length = 64) private String fingerprint;
    @Column(name = "short_link_id", nullable = false) private Long shortLinkId;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
    protected IdempotencyKey() {}
    public IdempotencyKey(String requestKey, String fingerprint, Long shortLinkId, Instant createdAt) { ... }
    // getters only
}
```

No JPA relationship to `ShortLink` — `short_link_id` is a plain foreign key column looked up via `ShortLinkRepository.findById`, per the "default to no relationship" rule. Column named `request_key`, not `key`, to avoid the SQL reserved word.

### Migration Notes
- New table `idempotency_key` only — fully additive, compatible with `ddl-auto: update`.
- `short_link.code` and all existing columns are unchanged; a caller-supplied alias is persisted through the existing constructor with no widening (upper bound 32 already matches `@Column(length = 32)`).
- No data is rewritten; nothing is dropped.
- **Retention/cleanup**: rows are deleted by `IdempotencyKeyCleanupTask`, a new `@Scheduled` method (`fixedRate`, hourly) that runs `deleteByCreatedAtBefore(now - ttlHours)`. This is the first scheduled work in the system, so `@EnableScheduling` is added to `UrlShortenerApplication`. Until the task runs, expired rows are inert — `isExpired` makes correctness independent of purge timing; the task only bounds table growth.
- `ShortenerProperties.reservedAliases()` and `.idempotencyKeyTtlHours()` have in-code defaults via `@DefaultValue`, so `application.yml` need not be touched; operators may add `app.shortener.reserved-aliases` / `app.shortener.idempotency-key-ttl-hours` later to override.

## Risks & Trade-offs

- **Fingerprint brittleness**: the fingerprint only covers `longUrl` and `alias`. Any future field added to `CreateShortLinkRequest` must be added to `IdempotencyFingerprint.compute` deliberately, or a semantically different replay would be accepted as a match.
- **Unbounded `Idempotency-Key` header value**: nothing validates its length before the DB column bound (255). An oversized header causes a `DataIntegrityViolationException` that is only caught around the final `save`, not around the initial lookup — a very long key on first use still surfaces correctly as a translated conflict via the same catch, but this relies on the insert path being the only place the constraint can fire; worth tightening later with an explicit length check if abuse is observed.
- **No caller/tenant scoping on the idempotency key**: since the system has no authentication layer, the key is global across all callers. Two unrelated clients choosing the same key value within the TTL will collide. This is an unavoidable consequence of the current system having no identity concept, not a defect in this design, but it should be revisited once auth exists.
- **Catch-and-translate on `DataIntegrityViolationException`**: both the alias-race path and the idempotency-race path catch this exception inside the write transaction and immediately rethrow a different exception without retrying or attempting further work — compliant with the "no retry in the same transaction" rule, but it is a subtle distinction worth flagging for reviewers since the surface pattern (catch a constraint violation) looks similar to the prohibited one.

## Open Questions

NONE

## Approval Note

This design is ready for human sign-off before implementation.