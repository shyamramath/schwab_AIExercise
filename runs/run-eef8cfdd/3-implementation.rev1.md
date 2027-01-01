## Change Summary

This change extends the create-link flow (capability 2) with two independent, composable features: caller-supplied aliases and idempotent retries via the `Idempotency-Key` header. `CreateShortLinkRequest` gains an optional `alias` field validated by pattern match at the boundary; `ShortLinkService` now checks the alias against a configurable reserved-words list and against existing codes before falling back to the existing random-code generator for the alias-less path, leaving capability 1's behaviour untouched. A new `IdempotencyKey` entity/repository/service triad persists only a key, a SHA-256 body fingerprint, and a bare `short_link_id` reference — no stored response copy — so that a replay re-renders through the exact same `toResponse(ShortLink)` mapper the creation path uses, guaranteeing the replayed response cannot drift from the original. The key record is written only on successful creation, in the same `@Transactional` method as the link insert, so a failing attempt (bad alias, reserved alias, taken alias) leaves no trace and a retry always re-validates from scratch. Three new domain exceptions (`AliasAlreadyExistsException`, `ReservedAliasException`, `IdempotencyKeyConflictException`) plus a generic `DataIntegrityViolationException` handler are added to the existing `@RestControllerAdvice`, all mapping to `409`. `ShortenerProperties` gains two new configuration fields (`reservedAliases`, `idempotencyKeyTtl`), both with defaults, consistent with the "every property needs a default" standard. The new table is additive only; no existing table or column is touched.

## Changed Files

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/config/ShortenerProperties.java
```java
package com.schwab.urlshortener.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;
import java.util.Set;

/**
 * Binds the {@code app.shortener.*} configuration block. Every field carries a default so a
 * missing key surfaces as a documented fallback rather than a {@code NullPointerException} at
 * first use.
 */
@ConfigurationProperties(prefix = "app.shortener")
public record ShortenerProperties(
    @DefaultValue("http://localhost:8080") String baseUrl,
    @DefaultValue("7") int codeLength,
    @DefaultValue("5") int codeGenerationMaxAttempts,
    @DefaultValue({"api", "h2-console", "actuator", "error", "favicon.ico"}) Set<String> reservedAliases,
    @DefaultValue("24h") Duration idempotencyKeyTtl
) {
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/dto/CreateShortLinkRequest.java
```java
package com.schwab.urlshortener.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/**
 * Request body for creating a short link. {@code alias} is optional: when absent, a random code
 * is generated; when present, it must match the fixed alias pattern and is used verbatim as the
 * resulting code. Validation of a non-null alias against the pattern happens at the controller
 * boundary via Jakarta Validation; a {@code null} alias is valid and simply skips the pattern
 * check.
 */
public record CreateShortLinkRequest(
    @NotBlank(message = "longUrl must not be blank")
    @Pattern(regexp = "^https?://\\S+$", message = "longUrl must be a valid http(s) URL")
    String longUrl,

    @Pattern(
        regexp = "^[A-Za-z0-9_-]{3,32}$",
        message = "alias must be 3-32 characters of letters, digits, underscore or hyphen"
    )
    String alias
) {
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/model/IdempotencyKey.java
```java
package com.schwab.urlshortener.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.Objects;

/**
 * Records that a given {@code Idempotency-Key} has already produced a successful link creation.
 * Stores only a reference to the resulting {@link ShortLink} row, not a copy of the response —
 * replays are re-rendered from that row through the same mapper the creation path uses, so the
 * two can never diverge. Only successful creations are recorded here; a failed attempt never
 * reaches this table, so a retry after a failure is always re-validated from scratch.
 */
@Entity
@Table(
    name = "idempotency_key",
    indexes = @Index(name = "idx_idempotency_key_value", columnList = "key_value", unique = true)
)
public class IdempotencyKey {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "key_value", nullable = false, unique = true, length = 255)
    private String keyValue;

    @Column(name = "fingerprint", nullable = false, length = 64)
    private String fingerprint;

    @Column(name = "short_link_id", nullable = false)
    private Long shortLinkId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected IdempotencyKey() {
        // required by JPA; not for application use
    }

    public IdempotencyKey(String keyValue, String fingerprint, Long shortLinkId, Instant createdAt) {
        this.keyValue = Objects.requireNonNull(keyValue, "keyValue must not be null");
        this.fingerprint = Objects.requireNonNull(fingerprint, "fingerprint must not be null");
        this.shortLinkId = Objects.requireNonNull(shortLinkId, "shortLinkId must not be null");
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt must not be null");
    }

    public Long getId() {
        return id;
    }

    public String getKeyValue() {
        return keyValue;
    }

    public String getFingerprint() {
        return fingerprint;
    }

    public Long getShortLinkId() {
        return shortLinkId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    /**
     * Renews this record in place for a new successful creation under the same key, reusing the
     * row rather than deleting and re-inserting — a delete-then-insert within the same flush
     * would risk a transient unique-constraint clash on {@code key_value}.
     */
    public void renew(String fingerprint, Long shortLinkId, Instant createdAt) {
        this.fingerprint = Objects.requireNonNull(fingerprint, "fingerprint must not be null");
        this.shortLinkId = Objects.requireNonNull(shortLinkId, "shortLinkId must not be null");
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt must not be null");
    }
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/repository/IdempotencyKeyRepository.java
```java
package com.schwab.urlshortener.repository;

import com.schwab.urlshortener.model.IdempotencyKey;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface IdempotencyKeyRepository extends JpaRepository<IdempotencyKey, Long> {

    Optional<IdempotencyKey> findByKeyValue(String keyValue);
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/service/IdempotencyService.java
```java
package com.schwab.urlshortener.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.schwab.urlshortener.dto.CreateShortLinkRequest;
import com.schwab.urlshortener.model.IdempotencyKey;
import com.schwab.urlshortener.repository.IdempotencyKeyRepository;
import org.springframework.stereotype.Service;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;

/**
 * Owns the read/renew-or-insert lifecycle of idempotency key records, keeping that concern out
 * of {@link ShortLinkService}. Callers write a record only after a successful creation; a failed
 * attempt must never reach {@link #recordSuccess}.
 */
@Service
public class IdempotencyService {

    private final IdempotencyKeyRepository repository;
    private final ObjectMapper objectMapper;

    public IdempotencyService(IdempotencyKeyRepository repository, ObjectMapper objectMapper) {
        this.repository = repository;
        this.objectMapper = objectMapper;
    }

    /**
     * Computes a SHA-256 fingerprint of the canonical JSON representation of the request, so
     * that semantically identical bodies hash identically.
     *
     * @throws IllegalStateException if the request cannot be serialized or SHA-256 is unavailable
     */
    public String computeFingerprint(CreateShortLinkRequest request) {
        byte[] canonical = serialize(request);
        byte[] hash = sha256(canonical);
        return HexFormat.of().formatHex(hash);
    }

    public Optional<IdempotencyKey> findRecord(String keyValue) {
        return repository.findByKeyValue(keyValue);
    }

    /**
     * A record is expired once its age exceeds {@code ttl} at the moment of lookup; an expired
     * record is treated as if it did not exist, so the request is processed as a fresh attempt.
     */
    public boolean isExpired(IdempotencyKey record, Duration ttl) {
        return record.getCreatedAt().plus(ttl).isBefore(Instant.now());
    }

    /**
     * Persists the outcome of a successful creation under the given key. Renews an existing
     * (necessarily expired, since a live match is replayed before this is reached) row in place
     * rather than deleting and re-inserting, to avoid a transient unique-constraint clash at
     * flush time within the same transaction.
     */
    public void recordSuccess(String keyValue, String fingerprint, Long shortLinkId) {
        Optional<IdempotencyKey> existing = repository.findByKeyValue(keyValue);
        if (existing.isPresent()) {
            existing.get().renew(fingerprint, shortLinkId, Instant.now());
        } else {
            repository.save(new IdempotencyKey(keyValue, fingerprint, shortLinkId, Instant.now()));
        }
    }

    private byte[] serialize(CreateShortLinkRequest request) {
        try {
            return objectMapper.writeValueAsBytes(request);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Unable to serialize request for idempotency fingerprint", e);
        }
    }

    private byte[] sha256(byte[] input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return digest.digest(input);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not available", e);
        }
    }
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/service/ShortLinkService.java
```java
package com.schwab.urlshortener.service;

import com.schwab.urlshortener.config.ShortenerProperties;
import com.schwab.urlshortener.dto.CreateShortLinkRequest;
import com.schwab.urlshortener.dto.ShortLinkResponse;
import com.schwab.urlshortener.exception.AliasAlreadyExistsException;
import com.schwab.urlshortener.exception.IdempotencyKeyConflictException;
import com.schwab.urlshortener.exception.ReservedAliasException;
import com.schwab.urlshortener.exception.ShortLinkNotFoundException;
import com.schwab.urlshortener.model.IdempotencyKey;
import com.schwab.urlshortener.model.ShortLink;
import com.schwab.urlshortener.repository.ShortLinkRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;

/**
 * Owns the behaviour and transaction boundaries for creating and resolving short links,
 * including optional caller-supplied aliases and idempotent retries.
 */
@Service
public class ShortLinkService {

    private final ShortLinkRepository repository;
    private final CodeGeneratorService codeGenerator;
    private final ShortenerProperties properties;
    private final IdempotencyService idempotencyService;

    public ShortLinkService(
        ShortLinkRepository repository,
        CodeGeneratorService codeGenerator,
        ShortenerProperties properties,
        IdempotencyService idempotencyService
    ) {
        this.repository = repository;
        this.codeGenerator = codeGenerator;
        this.properties = properties;
        this.idempotencyService = idempotencyService;
    }

    /**
     * Creates a short link for the given request, optionally guarded by an idempotency key.
     *
     * <p>When {@code idempotencyKey} is non-blank and refers to an unexpired record whose stored
     * fingerprint matches this request's body, the original response is replayed verbatim and no
     * new link is created. When the key is present but the fingerprint differs, the request is
     * rejected. When the key is absent, blank, not found, or expired, the request is processed as
     * a fresh creation attempt. A record is written under the key only after a successful
     * creation, in this same transaction; a failed attempt leaves no record.
     *
     * @throws ReservedAliasException if the caller-supplied alias is on the reserved list
     * @throws AliasAlreadyExistsException if the caller-supplied alias is already bound to a link
     * @throws IdempotencyKeyConflictException if the key is reused with a different body
     * @throws com.schwab.urlshortener.exception.CodeGenerationException if no alias was supplied
     *         and a unique code cannot be produced within the configured number of attempts
     */
    @Transactional
    public ShortLinkResponse createShortLink(CreateShortLinkRequest request, String idempotencyKey) {
        boolean hasKey = idempotencyKey != null && !idempotencyKey.isBlank();
        String fingerprint = hasKey ? idempotencyService.computeFingerprint(request) : null;

        if (hasKey) {
            Optional<ShortLinkResponse> replay = tryReplay(idempotencyKey, fingerprint);
            if (replay.isPresent()) {
                return replay.get();
            }
        }

        ShortLink link = createNewLink(request);

        if (hasKey) {
            idempotencyService.recordSuccess(idempotencyKey, fingerprint, link.getId());
        }

        return toResponse(link);
    }

    /**
     * Looks up the long URL for a short code.
     *
     * @throws ShortLinkNotFoundException if no link exists for the given code
     */
    @Transactional(readOnly = true)
    public String resolve(String code) {
        ShortLink link = repository.findByCode(code)
            .orElseThrow(() -> new ShortLinkNotFoundException(code));
        return link.getLongUrl();
    }

    private Optional<ShortLinkResponse> tryReplay(String idempotencyKey, String fingerprint) {
        Optional<IdempotencyKey> existing = idempotencyService.findRecord(idempotencyKey);
        if (existing.isEmpty() || idempotencyService.isExpired(existing.get(), properties.idempotencyKeyTtl())) {
            return Optional.empty();
        }

        IdempotencyKey record = existing.get();
        if (!record.getFingerprint().equals(fingerprint)) {
            throw new IdempotencyKeyConflictException(idempotencyKey);
        }

        ShortLink original = repository.findById(record.getShortLinkId())
            .orElseThrow(() -> new IllegalStateException(
                "idempotency record references missing short link id " + record.getShortLinkId()));
        return Optional.of(toResponse(original));
    }

    private ShortLink createNewLink(CreateShortLinkRequest request) {
        String code = resolveCode(request.alias());
        return repository.save(new ShortLink(code, request.longUrl(), Instant.now()));
    }

    private String resolveCode(String alias) {
        if (alias == null) {
            return codeGenerator.generateUniqueCode();
        }
        if (properties.reservedAliases().contains(alias)) {
            throw new ReservedAliasException(alias);
        }
        if (repository.existsByCode(alias)) {
            throw new AliasAlreadyExistsException(alias);
        }
        return alias;
    }

    private ShortLinkResponse toResponse(ShortLink link) {
        String shortUrl = properties.baseUrl() + "/" + link.getCode();
        return new ShortLinkResponse(link.getCode(), shortUrl, link.getLongUrl(), link.getCreatedAt());
    }
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/controller/ShortLinkController.java
```java
package com.schwab.urlshortener.controller;

import com.schwab.urlshortener.dto.CreateShortLinkRequest;
import com.schwab.urlshortener.dto.ShortLinkResponse;
import com.schwab.urlshortener.service.ShortLinkService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/links")
public class ShortLinkController {

    private final ShortLinkService shortLinkService;

    public ShortLinkController(ShortLinkService shortLinkService) {
        this.shortLinkService = shortLinkService;
    }

    @PostMapping
    public ResponseEntity<ShortLinkResponse> create(
        @Valid @RequestBody CreateShortLinkRequest request,
        @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey
    ) {
        ShortLinkResponse response = shortLinkService.createShortLink(request, idempotencyKey);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/exception/AliasAlreadyExistsException.java
```java
package com.schwab.urlshortener.exception;

/**
 * Thrown when a caller-supplied alias is already bound to an existing short link.
 */
public class AliasAlreadyExistsException extends RuntimeException {

    public AliasAlreadyExistsException(String alias) {
        super("Alias '" + alias + "' is already in use");
    }
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/exception/ReservedAliasException.java
```java
package com.schwab.urlshortener.exception;

/**
 * Thrown when a caller-supplied alias matches a reserved word and cannot be used as a short code.
 */
public class ReservedAliasException extends RuntimeException {

    public ReservedAliasException(String alias) {
        super("Alias '" + alias + "' is reserved and cannot be used");
    }
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/exception/IdempotencyKeyConflictException.java
```java
package com.schwab.urlshortener.exception;

/**
 * Thrown when an {@code Idempotency-Key} is reused with a request body whose fingerprint does
 * not match the one recorded for the original, unexpired use of that key.
 */
public class IdempotencyKeyConflictException extends RuntimeException {

    public IdempotencyKeyConflictException(String idempotencyKey) {
        super("Idempotency-Key '" + idempotencyKey + "' was already used with a different request body");
    }
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/exception/GlobalExceptionHandler.java
```java
package com.schwab.urlshortener.exception;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.stream.Collectors;

/**
 * Single point mapping domain exceptions and validation failures to RFC 7807
 * {@link ProblemDetail} responses. Services and controllers stay unaware of HTTP status codes.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(ShortLinkNotFoundException.class)
    public ProblemDetail handleNotFound(ShortLinkNotFoundException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
    }

    @ExceptionHandler(CodeGenerationException.class)
    public ProblemDetail handleGenerationExhausted(CodeGenerationException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage());
    }

    @ExceptionHandler(AliasAlreadyExistsException.class)
    public ProblemDetail handleAliasAlreadyExists(AliasAlreadyExistsException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
    }

    @ExceptionHandler(ReservedAliasException.class)
    public ProblemDetail handleReservedAlias(ReservedAliasException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
    }

    @ExceptionHandler(IdempotencyKeyConflictException.class)
    public ProblemDetail handleIdempotencyConflict(IdempotencyKeyConflictException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ProblemDetail handleDataIntegrityViolation(DataIntegrityViolationException ex) {
        // Covers the alias-uniqueness and idempotency-key races that slip past the
        // pre-insert check; the database's unique constraint is the actual guard.
        return ProblemDetail.forStatusAndDetail(
            HttpStatus.CONFLICT,
            "The request conflicts with an existing resource. Please retry with a different value."
        );
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ProblemDetail handleValidation(MethodArgumentNotValidException ex) {
        String detail = ex.getBindingResult().getFieldErrors().stream()
            .map(fieldError -> fieldError.getField() + ": " + fieldError.getDefaultMessage())
            .collect(Collectors.joining("; "));
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, detail);
    }
}
```

## Migration Notes

This change is purely additive. One new table, `idempotency_key`, is introduced with columns `id` (identity PK), `key_value` (unique-indexed `varchar`), `fingerprint` (`varchar(64)`), `short_link_id` (`bigint not null`, a bare value with no database foreign key, per the no-relationship default), and `created_at` (`timestamp not null`). No column or index on the existing `short_link` table is altered. `ddl-auto: update` will create this table at startup; no existing data is touched or at risk. Two new configuration keys are introduced under `app.shortener.*` — `reserved-aliases` (defaults to `api,h2-console,actuator,error,favicon.ico`) and `idempotency-key-ttl` (defaults to `24h`) — both optional with defaults, so `application.yml` does not need to change for this deployment to start correctly; operators who want different values can add these keys.

## Rollback Plan

Revert the changed files to their prior versions (remove the `alias` field, idempotency service/model/repository, and the new exception handlers; restore the single-argument `createShortLink(request)` and the controller without the header parameter). Because the schema change is additive, no migration needs to be undone — the `idempotency_key` table can simply be left unused and empty after rollback, or dropped manually as an out-of-band operational cleanup if desired (not part of this pipeline, since dropping a table requires explicit human-approved action). No data in `short_link` is affected by rollback in either direction.

## Open Questions

NONE