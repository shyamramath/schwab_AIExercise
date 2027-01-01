## Impacted Components

- `dto/CreateShortLinkRequest` — add optional `alias` field, validated with `@Pattern(regexp = "^[A-Za-z0-9_-]{3,32}$")` (no `@NotBlank`, so `null` stays valid and the pattern only applies when supplied).
- `config/ShortenerProperties` — add `reservedAliases` (`Set<String>`, `@DefaultValue` of `api,h2-console,actuator,error,favicon.ico`) and `idempotencyKeyTtl` (`Duration`, `@DefaultValue("24h")`), both under `app.shortener.*`.
- `model/IdempotencyKey` (new) — persists `keyValue`, `fingerprint`, `shortLinkId`, `createdAt`. New table `idempotency_key`, additive only.
- `repository/IdempotencyKeyRepository` (new) — `Optional<IdempotencyKey> findByKeyValue(String keyValue)`.
- `service/ShortLinkService` — `createShortLink` gains a `String idempotencyKey` parameter and alias handling; the private `toResponse(ShortLink)` mapper (already present) becomes the single place both the creation path and the idempotent-replay path render a `ShortLinkResponse`.
- `service/IdempotencyService` (new) — computes the SHA-256 fingerprint of the canonicalized request body and owns the `IdempotencyKeyRepository` read/renew-or-insert logic, keeping that concern out of `ShortLinkService`.
- `repository/ShortLinkRepository` — no signature change; `existsByCode` and `findByCode`/`findById` are reused for alias-taken checks and replay lookups.
- `exception` package — add `AliasAlreadyExistsException`, `ReservedAliasException`, `IdempotencyKeyConflictException` (all 409); `GlobalExceptionHandler` gains handlers for these plus a generic `DataIntegrityViolationException` → 409 handler for the unique-constraint race.
- `controller/ShortLinkController` — `create` reads the optional `Idempotency-Key` header via `@RequestHeader(required = false)` and passes it through unchanged; no branching logic added here.

## Design

**Alias path.** `CreateShortLinkRequest.alias()` is optional. Format is enforced by `@Pattern` at the controller boundary (400 on mismatch, unaffected by whether the field is blank). Inside `ShortLinkService`, a new private `createNewLink(request)`:
- if `alias() != null`: reject with `ReservedAliasException` if it's in `properties.reservedAliases()`, else reject with `AliasAlreadyExistsException` if `repository.existsByCode(alias)`, else use it verbatim as `code`.
- else: `codeGenerator.generateUniqueCode()` exactly as today.

Both checks run before insert as an optimization; the database's unique index on `short_link.code` remains the actual race guard, exactly as the existing `CodeGeneratorService` Javadoc already states for random codes. A losing concurrent alias insert surfaces as `DataIntegrityViolationException`, mapped generically to 409.

**Idempotency path.** `ShortLinkService.createShortLink(request, idempotencyKey)`, still a single `@Transactional` method (one unit of work per the requirement that the key record and link insert share a transaction):

```java
@Transactional
public ShortLinkResponse createShortLink(CreateShortLinkRequest request, String idempotencyKey) {
    boolean hasKey = idempotencyKey != null && !idempotencyKey.isBlank();
    String fingerprint = hasKey ? idempotencyService.computeFingerprint(request) : null;

    if (hasKey) {
        Optional<IdempotencyKey> existing = idempotencyService.findRecord(idempotencyKey);
        if (existing.isPresent() && !idempotencyService.isExpired(existing.get(), properties.idempotencyKeyTtl())) {
            IdempotencyKey record = existing.get();
            if (!record.getFingerprint().equals(fingerprint)) {
                throw new IdempotencyKeyConflictException(idempotencyKey);
            }
            ShortLink original = repository.findById(record.getShortLinkId())
                .orElseThrow(() -> new IllegalStateException(
                    "idempotency record references missing short link id " + record.getShortLinkId()));
            return toResponse(original); // same mapper as a fresh creation — cannot drift
        }
    }

    ShortLink link = createNewLink(request);

    if (hasKey) {
        idempotencyService.recordSuccess(idempotencyKey, fingerprint, link.getId());
    }

    return toResponse(link);
}
```

`IdempotencyService.recordSuccess` either renews the existing (expired) row in place (`IdempotencyKey.renew(fingerprint, shortLinkId, now)`, an `UPDATE`) or inserts a new one — it never deletes-then-inserts, which would risk a transient unique-constraint clash at flush time within the same transaction.

This satisfies the reviewer's change directly: `IdempotencyKey` stores only `short_link_id` (a plain FK value, no relationship mapping, per "default to no relationship"); there is no serialized response body or status anywhere. Replay re-renders through the exact same `toResponse(ShortLink)` private method the creation path uses, so the two paths cannot diverge, and the contract ("201, identical body on replay") holds as a consequence of rendering from the same row plus `app.shortener.base-url`, not by storing a copy.

Because the `short_link` insert (IDENTITY generation) and the `idempotency_key` write happen in one Spring-managed transaction, a losing concurrent request on the same key rolls back *both* statements on constraint failure — no orphan link is left behind, and the loser receives a deterministic 409 via the generic `DataIntegrityViolationException` handler. No retry is attempted inside that transaction; the exception is allowed to propagate to the advice layer, consistent with the transaction standard.

Per the already-answered questions: only successful creation writes an `IdempotencyKey` row; any thrown exception (`ReservedAliasException`, `AliasAlreadyExistsException`, `MethodArgumentNotValidException`) leaves no record, so a retry with the same key always re-validates from scratch.

**Schema effect.** One new table, `idempotency_key` (`id` identity PK, `key_value` unique-indexed `varchar`, `fingerprint` `varchar(64)`, `short_link_id` `bigint not null`, `created_at` timestamp not null). No existing table or column is touched — purely additive, consistent with `ddl-auto: update`.

## Risks & Trade-offs

- Mapping `DataIntegrityViolationException` generically to 409 in `GlobalExceptionHandler` is intentionally broad: it catches the alias-uniqueness race and the idempotency-key race with one handler, but it would also turn any other future unique-constraint violation into a 409 rather than a 500. Accepted because it keeps the concurrency guarantee without pessimistic locking; worth narrowing later if a new unique constraint is added whose violation should *not* read as a client conflict.
- No scheduled purge of expired `idempotency_key` rows (carried over from the prior approved decision) — the table grows unboundedly over the service's lifetime. Acceptable for now; revisit if retention becomes an operational concern.
- Only successful creations are idempotency-protected (per the answered question): a failed attempt under a key is fully re-validated on retry, including re-deriving the same deterministic error for an uncorrected body. This is the desired behaviour but means the table can never answer "was this key ever presented," only "did it ever succeed."
- `idempotency_key.short_link_id` is a bare FK value with no database-level foreign key constraint (per the no-relationship default). Referential integrity between it and `short_link.id` is upheld only by the fact that `ShortLink` rows are never deleted or mutated; if a future change ever removed link rows, this reference would dangle silently.

## Open Questions
NONE

## Approval Note

This design replaces the stored response blob with a `short_link_id` reference re-rendered through the existing creation mapper as required, and is ready for human sign-off before implementation.