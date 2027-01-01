## Impacted Components

- **`dto/CreateShortLinkRequest`** — add an optional `alias` field, validated with `@Pattern(regexp = "^[A-Za-z0-9_-]{3,32}$")` (null-safe: Jakarta Validation treats `null` as valid for `@Pattern`, so the field stays optional).
- **`dto/ShortLinkResponse`** — unchanged in shape, but now doubles as the persisted/replayed idempotent response body, so its JSON shape becomes part of what gets stored.
- **`model/ShortLink`** — unchanged. Its existing `@Column(name = "code", unique = true)` constraint is reused as the DB-level backstop for alias collisions; no schema change needed here.
- **`model/IdempotencyKey` (new)** — persists `key` (unique), `fingerprint` (SHA-256 hex of the canonical request body), `responseStatus`, `responseBody` (the serialized `ShortLinkResponse` JSON, `@Lob`), and `createdAt` (`Instant`). Additive new table only.
- **`repository/ShortLinkRepository`** — unchanged; `existsByCode` is reused for the alias-availability check.
- **`repository/IdempotencyKeyRepository` (new)** — `Optional<IdempotencyKey> findByKey(String key)`.
- **`service/ShortLinkService`** — `createShortLink` gains a second parameter (the idempotency key, nullable); adds alias-resolution and idempotency-replay branches, all inside the existing `@Transactional` boundary.
- **`service/CodeGeneratorService`** — unchanged; invoked only when no alias is supplied, exactly as today.
- **`service/IdempotencyKeyService` (new)** — owns fingerprinting (canonical JSON → SHA-256), TTL-aware lookup (`findValid(key, ttl)`), and save/serialize-deserialize of the stored response. Keeps all idempotency read/write logic in one class per the caching-region rule.
- **`controller/ShortLinkController`** — `create` gains `@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey`, passed straight through to the service. No conditional logic added to the controller.
- **`exception/AliasAlreadyExistsException`, `exception/ReservedAliasException`, `exception/IdempotencyKeyConflictException` (new)** — domain exceptions, HTTP-unaware.
- **`exception/GlobalExceptionHandler`** — add handlers for the three new exceptions (409 each) and for `org.springframework.dao.DataIntegrityViolationException` (409), which is the deterministic backstop for the concurrent-same-key race.
- **`config/ShortenerProperties`** — add `reservedAliases` (`List<String>`, `@DefaultValue` of `api,h2-console,actuator,error,favicon.ico`) and `idempotencyKeyTtl` (`Duration`, `@DefaultValue("24h")`). Existing fields (`baseUrl`, `codeLength`, `codeGenerationMaxAttempts`) are untouched.
- **`application.yml`** — add `app.shortener.reserved-aliases` and `app.shortener.idempotency-ttl` under the existing `app.shortener` block. Additive only; no existing key's meaning changes.

## Design

**Request/response surface**
- `POST /api/v1/links` now accepts an optional `alias` field in the body and an optional `Idempotency-Key` request header. Both are additive; omitting them reproduces capability-1 behaviour exactly.
- Success is always `201 Created` with a `ShortLinkResponse`, whether the link is newly created or replayed from an idempotency record — no header or field marks a replay, per the settled decision.

**`ShortLinkService.createShortLink(CreateShortLinkRequest request, String idempotencyKey)`** (replaces the single-arg signature), `@Transactional`:

```
if (idempotencyKey present/non-blank):
    fingerprint = idempotencyKeyService.fingerprint(request)
    existing = idempotencyKeyService.findValid(idempotencyKey, properties.idempotencyKeyTtl())
    if existing present:
        if existing.fingerprint == fingerprint: return deserialize(existing.responseBody)
        else: throw IdempotencyKeyConflictException
    // else: fall through, treated as fresh
code = resolveCode(request)          // alias or generated
saved = repository.save(new ShortLink(code, request.longUrl(), now))
response = toResponse(saved)
if idempotencyKey present: idempotencyKeyService.save(idempotencyKey, fingerprint, 201, response, now)
return response
```

`resolveCode`:
```
if alias present:
    if reservedAliases.contains(alias): throw ReservedAliasException
    if repository.existsByCode(alias): throw AliasAlreadyExistsException
    return alias
return codeGenerator.generateUniqueCode()
```

The idempotency-record write happens in the same method, hence the same transaction, as the link insert — both commit or both roll back together, which is what makes the failure-writes-nothing guarantee automatic rather than something a later line has to remember.

**`IdempotencyKeyService`**
- `fingerprint(CreateShortLinkRequest)`: serializes the request to a canonical JSON form (stable field order, no incidental whitespace) via a dedicated `ObjectMapper`, then SHA-256-hashes it to a hex string.
- `findValid(key, ttl)`: `repository.findByKey(key)`, filtered to `createdAt.isAfter(now.minus(ttl))`; expired or absent both resolve to `Optional.empty()`, so the caller treats them identically as "fresh."
- `save(key, fingerprint, status, response, now)`: serializes `response` to JSON, persists an `IdempotencyKey` row.
- Deserialization of a replayed `responseBody` back into `ShortLinkResponse` happens here too, keeping both read and write sides of this cache region in one class.

**Data model**
- New table `idempotency_key(id, idempotency_key UNIQUE, fingerprint, response_status, response_body, created_at)`. Purely additive — no existing table touched. Under `ddl-auto: update` it is created on next startup.
- The unique constraint on `idempotency_key` is the concurrency guard: two concurrent requests sharing a key and falling through to "fresh" both attempt to insert a link and an idempotency row in their own transaction; the loser's insert throws `DataIntegrityViolationException`, rolling back its own link insert too (never caught-and-retried in the same transaction, per the transactions standard), and it propagates to `GlobalExceptionHandler`, which maps it to `409`. The winner's transaction commits both rows together. Net effect: exactly one link, one idempotency record, one deterministic error for the loser — satisfying the concurrency acceptance criterion without any in-service retry logic.

**Migration Notes**
- Additive-only: one new table, no altered or dropped columns, no rewritten rows. Safe to run twice (the `idempotency_key` unique constraint is the only thing enforcing exactly-once, and it is idempotent by nature — re-running migration doesn't touch existing rows).

## Risks & Trade-offs

- Storing the full serialized `ShortLinkResponse` JSON in `idempotency_key.response_body` duplicates data already in `short_link` and couples the stored bytes to today's DTO shape; a future rename of a `ShortLinkResponse` field (itself disallowed by the compatibility rule, but worth flagging) would make any record written before the rename undeserializable during its remaining TTL. Mitigated by the 24h default TTL, which bounds the blast radius.
- Falling back to `DataIntegrityViolationException → 409` as the concurrency backstop is intentionally coarse: it will also catch any other unique-constraint violation reaching this code path (e.g., a genuine alias race between the `existsByCode` check and the insert) and report it identically as a generic conflict. This is correct behaviour for the caller but means the `detail` text must stay generic rather than naming which constraint fired, per the error-handling standard's ban on leaking internal detail — so operators lose some diagnosability in exchange for a deterministic, non-leaky client response.
- Per the explicit human decision, idempotency protection is success-only: a failed attempt (bad alias, reserved alias, fingerprint mismatch) writes nothing, so a retry with the same key always re-validates from scratch. This is the documented, deliberate choice, but it is an asymmetry relative to schemes (Stripe's) that cache every outcome — a caller who expects a replayed error on retry will instead get a fresh evaluation.
- `ShortenerProperties` grows to carry code-generation, alias-reservation, and idempotency-TTL concerns in one record; acceptable at this size, but a further capability adding more config (rate limiting already pending in capability 5) may warrant splitting into per-concern `@ConfigurationProperties` records.

## Open Questions

NONE

## Approval Note

This design is ready for human sign-off before implementation.