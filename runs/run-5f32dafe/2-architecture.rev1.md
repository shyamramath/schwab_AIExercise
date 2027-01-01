## Impacted Components

- `dto/CreateShortLinkRequest` — add an optional `alias` field with `@Pattern(regexp = "^[A-Za-z0-9_-]{3,32}$")` (no `@NotBlank`, since it's optional); malformed alias must fail validation before the controller method body runs, producing the existing `MethodArgumentNotValidException` → 400 path.
- `config/ShortenerProperties` — add two new bound properties under `app.shortener`: `reservedAliases` (`List<String>`, seeded default `api, h2-console, actuator, error, favicon.ico`) and `idempotencyKeyTtlHours` (default `24`). Both need an explicit default in the record/binding so a missing key never surfaces as an NPE at first use.
- `model/IdempotencyKey` — new entity, new table, additive only. Stores `key`, `fingerprint` (SHA-256 hex), `shortLinkId` (plain FK, no relationship — per "default to no relationship"), `createdAt`.
- `repository/IdempotencyKeyRepository` — new `JpaRepository<IdempotencyKey, Long>` with derived methods `findByKey(String key)` and `deleteByKey(String key)`.
- `service/ShortLinkService` — `createShortLink` signature extended to accept the optional idempotency key; adds alias resolution (reserved-check, taken-check), fingerprint computation, idempotency-record lookup/replay/conflict logic. `CodeGeneratorService` is unchanged and only invoked when no alias is supplied.
- `controller/ShortLinkController` — `create` gains `@RequestHeader(value = "Idempotency-Key", required = false)` and now sets a `Location` header on the `201` response (currently absent), since a replayed idempotent response must reproduce it identically.
- `exception/AliasReservedException`, `exception/AliasAlreadyTakenException`, `exception/IdempotencyKeyConflictException` — new domain exceptions, no HTTP knowledge.
- `exception/GlobalExceptionHandler` — three new `@ExceptionHandler` methods mapping the above to `409` `ProblemDetail`s, alongside the existing handlers.

## Design

**Alias validation and resolution**

`CreateShortLinkRequest.alias()` is validated at the DTO boundary (`[A-Za-z0-9_-]{3,32}`, optional) — malformed input never reaches the service, giving 400 for free via the existing `MethodArgumentNotValidException` handler.

In `ShortLinkService`, a private `resolveCode(String alias)` replaces the unconditional call to `codeGenerator.generateUniqueCode()`:
```java
private String resolveCode(String alias) {
    if (alias == null || alias.isBlank()) {
        return codeGenerator.generateUniqueCode();
    }
    if (properties.reservedAliases().contains(alias)) {
        throw new AliasReservedException(alias);
    }
    if (repository.existsByCode(alias)) {
        throw new AliasAlreadyTakenException(alias);
    }
    return alias;
}
```
The alias is persisted into the existing `ShortLink.code` column verbatim (case-sensitive, no transformation) — no entity or column change. The DB's existing unique index on `code` remains the real safety net: if a concurrent insert races past the `existsByCode` check, `repository.save` throws `DataIntegrityViolationException`, which is caught **once, to translate — never to retry** — into `AliasAlreadyTakenException` (the transaction is already rollback-only at that point; we let it roll back and propagate the translated exception rather than attempt any further write).

**Idempotency**

`ShortLinkController.create` passes the raw header value into `ShortLinkService.createShortLink(request, idempotencyKey)`. The whole flow is one `@Transactional` method:

```java
@Transactional
public ShortLinkResponse createShortLink(CreateShortLinkRequest request, String idempotencyKey) {
    if (idempotencyKey != null) {
        Optional<IdempotencyKey> existing = idempotencyKeyRepository.findByKey(idempotencyKey);
        String fingerprint = fingerprint(request);
        if (existing.isPresent() && !isExpired(existing.get())) {
            if (existing.get().getFingerprint().equals(fingerprint)) {
                return toResponse(findShortLinkOrThrow(existing.get().getShortLinkId()));
            }
            throw new IdempotencyKeyConflictException(idempotencyKey);
        }
        existing.ifPresent(k -> idempotencyKeyRepository.deleteByKey(idempotencyKey)); // expired: free the key for rebind
    }

    String code = resolveCode(request.alias());
    ShortLink saved;
    try {
        saved = repository.save(new ShortLink(code, request.longUrl(), Instant.now()));
    } catch (DataIntegrityViolationException e) {
        throw new AliasAlreadyTakenException(code);
    }

    if (idempotencyKey != null) {
        try {
            idempotencyKeyRepository.save(
                new IdempotencyKey(idempotencyKey, fingerprint(request), saved.getId(), Instant.now()));
        } catch (DataIntegrityViolationException e) {
            throw new IdempotencyKeyConflictException(idempotencyKey);
        }
    }
    return toResponse(saved);
}
```

`fingerprint(request)` computes SHA-256 over a fixed, deterministic concatenation — `longUrl + "\u0000" + alias-or-empty` — hex-encoded, stored in `IdempotencyKey.fingerprint`. `isExpired` compares `createdAt.plus(Duration.ofHours(properties.idempotencyKeyTtlHours()))` against `Instant.now()` — expiry is a timestamp comparison at lookup time, not dependent on any purge having run. There is **no** `@Scheduled` task, no `@EnableScheduling`, and no delete-by-age repository query: per the rejected-revision feedback, expiry correctness is fully owned by `isExpired`, and nothing else reads or needs a bulk-purge query.

A request that fails alias validation or hits a 409 never reaches the `idempotencyKeyRepository.save` call, so the key is not consumed — a corrected retry with the same key is a first use, matching the accepted assumption.

`ShortLinkController.create` builds the `Location` header from `response.code()` (`URI.create(properties.baseUrl() + "/" + response.code())` via the existing `ShortLinkResponse`), so a verbatim replay reproduces status, body and `Location` identically, since both derive from the same stored `ShortLink` row.

### Migration Notes

- Both new tables/columns are additive: a new `idempotency_key` table and two new nullable-with-default `application.yml` keys (`app.shortener.reserved-aliases`, `app.shortener.idempotency-key-ttl-hours`). No existing column on `short_link` is altered, widened, or renamed. Compatible with `ddl-auto: update`.
- Expired `idempotency_key` rows are **not purged by any background process**. They remain in the table, correctly treated as expired by `isExpired` at lookup time, until the row is naturally overwritten by a future reuse of the same key or the process restarts.
- This is acceptable only because persistence is `jdbc:h2:mem`, which is wiped on every restart — growth is already bounded by process lifetime, not by any cleanup logic. **The moment this service points at a durable datastore, an explicit purge mechanism (scheduled task, TTL index, or equivalent) becomes necessary** to bound table growth; this design deliberately does not build one now, per reviewer direction, because the problem it would solve does not exist on the current deployment.

## Risks & Trade-offs

- **Delete-then-insert on expired-key reuse is not atomic.** Two concurrent requests replaying the same expired key could both pass the expiry check, both issue `deleteByKey`, and race on the subsequent insert. The loser gets `DataIntegrityViolationException` translated to `IdempotencyKeyConflictException` (409) rather than a successful fresh creation — an acceptable, rare edge case, but it means an expired-key race is slightly less permissive than a clean first use.
- **Catching `DataIntegrityViolationException` to translate rather than retry** is compliant with the transaction standard (no retry, no further write attempted on the rollback-only transaction), but it is a sharp edge: any future maintainer adding a retry loop around these catch blocks would reintroduce the `UnexpectedRollbackException` bug the standard warns about. Worth a code comment at each site.
- **Fingerprint scope is narrow by design** (`longUrl` + `alias` only). If later capabilities add more caller-supplied fields to `CreateShortLinkRequest` (e.g. expiry), the fingerprint function must be updated in lockstep or it will silently treat materially different requests as identical replays.
- **No purge mechanism** means the in-memory table grows for the life of the process; acceptable now, explicitly flagged as a future requirement the moment persistence becomes durable (see Migration Notes).

## Open Questions

NONE

## Approval Note

This design is ready for human sign-off before implementation.