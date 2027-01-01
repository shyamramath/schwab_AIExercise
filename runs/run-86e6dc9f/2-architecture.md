## Impacted Components

- **`dto/CreateShortLinkRequest.java`** — add an optional `alias` field validated with `@Pattern(regexp = "^[A-Za-z0-9_-]{3,32}$")`. Jakarta's `@Pattern` treats `null` as valid, so the field stays optional.
- **`dto/ShortLinkResponse.java`** — no shape change; reused unchanged for both fresh creation and idempotent replay responses.
- **`model/ShortLink.java`** — unchanged. The `code` column and its unique index already serve as the single namespace for both generated codes and caller-supplied aliases (per the stated assumption that aliases share the same identity constraint).
- **`model/IdempotencyKeyRecord.java`** *(new)* — entity storing `key`, `fingerprint` (SHA-256 hex), `shortLinkId` (plain FK, no relationship mapping), `createdAt`. Unique index on `key`.
- **`repository/IdempotencyKeyRepository.java`** *(new)* — `findByKey(String key)`.
- **`repository/ShortLinkRepository.java`** — unchanged; `existsByCode` and `findByCode` are reused for alias-uniqueness checks.
- **`service/ShortLinkService.java`** — `createShortLink` gains an overload/parameter for the idempotency key and alias-vs-generated-code branching; orchestrates the idempotency lookup, alias validation, and persistence in one transaction.
- **`service/IdempotencyService.java`** *(new)* — encapsulates fingerprint computation, TTL comparison, lookup, and the create-or-refresh of `IdempotencyKeyRecord`. Keeping idempotency reads and writes in one class satisfies the caching/consistency guidance of "one class owns a region."
- **`service/CodeGeneratorService.java`** — unchanged; still used only when no alias is supplied.
- **`config/ShortenerProperties.java`** — add `reservedAliases` (`Set<String>`, default `{api, h2-console, actuator, error, favicon.ico}`) and `idempotencyKeyTtlHours` (`long`, default `24`), both with compact-constructor defaults so a missing property never surfaces as an NPE. Existing accessors `baseUrl()`, `codeLength()`, `codeGenerationMaxAttempts()` are reused unchanged.
- **`controller/ShortLinkController.java`** — `create` gains `@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey`, passed straight to the service. No branching logic added in the controller.
- **`exception/`** — new domain exceptions: `ReservedAliasException`, `AliasAlreadyInUseException`, `IdempotencyKeyConflictException`. All extend `RuntimeException`, none reference HTTP.
- **`exception/GlobalExceptionHandler.java`** — new `@ExceptionHandler` entries mapping the three new exceptions to `409 Conflict`, plus a new handler for `DataIntegrityViolationException` → `409 Conflict` (covers the alias/key unique-constraint race, without retrying).

## Design

**Request shape**
```java
public record CreateShortLinkRequest(
    @NotBlank @Pattern(regexp = "^https?://\\S+$") String longUrl,
    @Pattern(regexp = "^[A-Za-z0-9_-]{3,32}$", message = "alias must match ^[A-Za-z0-9_-]{3,32}$") String alias
) {}
```

**Service flow** — `ShortLinkService.createShortLink(CreateShortLinkRequest request, String idempotencyKey)`, `@Transactional`:

1. If `idempotencyKey != null`, delegate to `IdempotencyService.findValid(idempotencyKey)`:
   - computes `fingerprint = sha256(canonicalize(request))` via a small deterministic canonical form (trim `longUrl`, trim/empty-string `alias`, concatenate field=value pairs in a fixed order, hash with `MessageDigest.getInstance("SHA-256")`).
   - looks up `IdempotencyKeyRecord` by key.
   - **not found** → proceed to normal creation path; after the link is saved, `IdempotencyService.record(key, fingerprint, linkId)` inserts a new row.
   - **found, `createdAt + ttl > now`, fingerprint matches** → fetch the referenced `ShortLink` by id and return its `ShortLinkResponse` with `201` (no new row).
   - **found, not expired, fingerprint differs** → throw `IdempotencyKeyConflictException` → `409`.
   - **found, expired** → proceed to normal creation path; after the link is saved, **update the existing row in place** (same `key`, new `fingerprint`/`shortLinkId`/`createdAt`) rather than inserting a second row with the same unique key — satisfies "replaced, not duplicated."
2. Alias branch (only reached when no short-circuiting replay occurred):
   - if `request.alias() != null`: reject case-sensitively if `properties.reservedAliases().contains(alias)` → `ReservedAliasException`; reject if `repository.existsByCode(alias)` → `AliasAlreadyInUseException`; else `code = alias`.
   - else: `code = codeGenerator.generateUniqueCode()` (unchanged).
3. `repository.save(new ShortLink(code, request.longUrl(), Instant.now()))`.
4. Build `ShortLinkResponse` exactly as today.

**Idempotency entity**
```java
@Entity
@Table(name = "idempotency_key",
       indexes = @Index(name = "idx_idempotency_key", columnList = "idempotency_key", unique = true))
class IdempotencyKeyRecord {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) Long id;
    @Column(name = "idempotency_key", nullable = false, unique = true, length = 255) String key;
    @Column(name = "fingerprint", nullable = false, length = 64) String fingerprint;
    @Column(name = "short_link_id", nullable = false) Long shortLinkId;
    @Column(name = "created_at", nullable = false) Instant createdAt;
}
```
No JPA relationship to `ShortLink` — the FK is stored and looked up explicitly, per the "default to no relationship" rule.

**Configuration** — `ShortenerProperties` compact constructor supplies defaults so `reserved-aliases` / `idempotency-key-ttl-hours` being absent from `application.yml` is not an error:
```java
public ShortenerProperties {
    if (reservedAliases == null || reservedAliases.isEmpty()) {
        reservedAliases = Set.of("api", "h2-console", "actuator", "error", "favicon.ico");
    }
    if (idempotencyKeyTtlHours <= 0) {
        idempotencyKeyTtlHours = 24;
    }
}
```

**No background purge** — expiry is purely `record.createdAt().plus(ttl).isBefore(Instant.now())`, evaluated at lookup time inside `IdempotencyService`.

**API surface** — one new optional request field, one new optional request header. No response field changes, no new endpoints, no status-code changes on the existing success path — additive per REST compatibility rules.

## Risks & Trade-offs

- **Race on concurrent identical requests** (same new `Idempotency-Key`, or same alias, submitted twice at once): the existence checks (`findByKey`, `existsByCode`) are TOCTOU-racy under concurrent load. Per the transaction standard we do not catch-and-retry `DataIntegrityViolationException` inside the same transaction; instead the second writer's insert fails on the unique constraint and is mapped by `GlobalExceptionHandler` to `409`. This is correct but means a legitimate concurrent duplicate submission surfaces as a conflict rather than silently succeeding — acceptable, but worth flagging since it's a slightly different failure mode than a clean "return the original" for the unlucky loser of the race.
- **Updating the expired idempotency row in place** (rather than deleting+inserting) avoids a unique-constraint bounce on the same key, but means the row's history is not retained — if future requirements ever need an idempotency-key audit trail, this design would need revisiting.
- **Fingerprint excludes request headers/caller identity** — two different callers replaying the same `Idempotency-Key` with the same body get the same cached link. This matches the stated requirement (key+fingerprint only) but is worth flagging as a scoping decision, since idempotency keys are not namespaced per caller/tenant.
- **Reserved-alias check is an in-memory `Set` lookup from config**, not a DB constraint — if the reserved list changes between deploys, previously-created links using a now-reserved alias remain resolvable (correct, per the no-repurposing constraint) but new collisions are only prevented going forward.

## Open Questions

NONE

## Approval Note

This design is ready for human sign-off before implementation.