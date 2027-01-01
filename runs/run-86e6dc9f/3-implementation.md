## Change Summary
This change extends link creation with two additive capabilities: caller-supplied short aliases and request-level idempotency via an `Idempotency-Key` header. The request DTO gains an optional `alias` field validated by pattern; the service layer now resolves either a caller-supplied alias (checked against a configurable reserved list and existing-code uniqueness) or the existing auto-generated code, using the same `code` column/constraint as before. A new `IdempotencyKeyRecord` entity and `IdempotencyService` encapsulate fingerprinting (SHA-256 over a canonical form of the request), TTL-based lookup, and in-place refresh of expired records, with `ShortLinkService` orchestrating the whole flow inside one transaction. New domain exceptions (`ReservedAliasException`, `AliasAlreadyInUseException`, `IdempotencyKeyConflictException`) and a `DataIntegrityViolationException` handler are added to `GlobalExceptionHandler`, all mapping to `409 Conflict`. `ShortenerProperties` gains two new configuration fields with safe defaults so absent configuration never causes an NPE. No existing endpoint shape, status code, or schema column changes; everything is additive per the approved design.

## Changed Files

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/config/ShortenerProperties.java
```java
package com.schwab.urlshortener.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.Set;

/**
 * Binds the {@code app.shortener} configuration prefix. Every field has a compact-constructor
 * default so a missing or blank property in {@code application.yml} never surfaces as a
 * {@code NullPointerException} at first use.
 */
@ConfigurationProperties(prefix = "app.shortener")
public record ShortenerProperties(
    String baseUrl,
    int codeLength,
    int codeGenerationMaxAttempts,
    Set<String> reservedAliases,
    long idempotencyKeyTtlHours
) {

    private static final String DEFAULT_BASE_URL = "http://localhost:8080";
    private static final int DEFAULT_CODE_LENGTH = 7;
    private static final int DEFAULT_CODE_GENERATION_MAX_ATTEMPTS = 5;
    private static final Set<String> DEFAULT_RESERVED_ALIASES =
        Set.of("api", "h2-console", "actuator", "error", "favicon.ico");
    private static final long DEFAULT_IDEMPOTENCY_KEY_TTL_HOURS = 24;

    public ShortenerProperties {
        if (baseUrl == null || baseUrl.isBlank()) {
            baseUrl = DEFAULT_BASE_URL;
        }
        if (codeLength <= 0) {
            codeLength = DEFAULT_CODE_LENGTH;
        }
        if (codeGenerationMaxAttempts <= 0) {
            codeGenerationMaxAttempts = DEFAULT_CODE_GENERATION_MAX_ATTEMPTS;
        }
        if (reservedAliases == null || reservedAliases.isEmpty()) {
            reservedAliases = DEFAULT_RESERVED_ALIASES;
        } else {
            reservedAliases = Set.copyOf(reservedAliases);
        }
        if (idempotencyKeyTtlHours <= 0) {
            idempotencyKeyTtlHours = DEFAULT_IDEMPOTENCY_KEY_TTL_HOURS;
        }
    }
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/model/IdempotencyKeyRecord.java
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
 * Records that a creation request bearing a given {@code Idempotency-Key} header produced a
 * specific short link, so a replay of the same key and body within the TTL window can be
 * answered without creating a duplicate link. Stores the referenced link's id as a plain
 * foreign key rather than a JPA relationship, per the "default to no relationship" rule.
 */
@Entity
@Table(
    name = "idempotency_key",
    indexes = @Index(name = "idx_idempotency_key", columnList = "idempotency_key", unique = true)
)
public class IdempotencyKeyRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "idempotency_key", nullable = false, unique = true, length = 255)
    private String key;

    @Column(name = "fingerprint", nullable = false, length = 64)
    private String fingerprint;

    @Column(name = "short_link_id", nullable = false)
    private Long shortLinkId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected IdempotencyKeyRecord() {
        // required by JPA; not for application use
    }

    public IdempotencyKeyRecord(String key, String fingerprint, Long shortLinkId, Instant createdAt) {
        this.key = Objects.requireNonNull(key, "key must not be null");
        this.fingerprint = Objects.requireNonNull(fingerprint, "fingerprint must not be null");
        this.shortLinkId = Objects.requireNonNull(shortLinkId, "shortLinkId must not be null");
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt must not be null");
    }

    /**
     * Overwrites this record's fingerprint, referenced link, and timestamp in place. Used when
     * the previously recorded key has expired and the current request is treated as fresh, so
     * the unique constraint on {@code key} is not violated by inserting a second row for it.
     */
    public void refresh(String fingerprint, Long shortLinkId, Instant createdAt) {
        this.fingerprint = Objects.requireNonNull(fingerprint, "fingerprint must not be null");
        this.shortLinkId = Objects.requireNonNull(shortLinkId, "shortLinkId must not be null");
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt must not be null");
    }

    public Long getId() {
        return id;
    }

    public String getKey() {
        return key;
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
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/repository/IdempotencyKeyRepository.java
```java
package com.schwab.urlshortener.repository;

import com.schwab.urlshortener.model.IdempotencyKeyRecord;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface IdempotencyKeyRepository extends JpaRepository<IdempotencyKeyRecord, Long> {

    Optional<IdempotencyKeyRecord> findByKey(String key);
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/exception/ReservedAliasException.java
```java
package com.schwab.urlshortener.exception;

/**
 * Thrown when a caller-supplied alias matches an entry on the configured reserved-alias list.
 */
public class ReservedAliasException extends RuntimeException {

    public ReservedAliasException(String alias) {
        super("Alias '" + alias + "' is reserved and cannot be used");
    }
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/exception/AliasAlreadyInUseException.java
```java
package com.schwab.urlshortener.exception;

/**
 * Thrown when a caller-supplied alias is already bound to an existing short link.
 */
public class AliasAlreadyInUseException extends RuntimeException {

    public AliasAlreadyInUseException(String alias) {
        super("Alias '" + alias + "' is already in use");
    }
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/exception/IdempotencyKeyConflictException.java
```java
package com.schwab.urlshortener.exception;

/**
 * Thrown when a supplied {@code Idempotency-Key} is still within its TTL window but the current
 * request body does not match the fingerprint recorded for the original request.
 */
public class IdempotencyKeyConflictException extends RuntimeException {

    public IdempotencyKeyConflictException(String key) {
        super("Idempotency-Key '" + key + "' was already used with a different request body");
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

    @ExceptionHandler(ReservedAliasException.class)
    public ProblemDetail handleReservedAlias(ReservedAliasException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
    }

    @ExceptionHandler(AliasAlreadyInUseException.class)
    public ProblemDetail handleAliasInUse(AliasAlreadyInUseException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
    }

    @ExceptionHandler(IdempotencyKeyConflictException.class)
    public ProblemDetail handleIdempotencyConflict(IdempotencyKeyConflictException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ProblemDetail handleDataIntegrityViolation(DataIntegrityViolationException ex) {
        return ProblemDetail.forStatusAndDetail(
            HttpStatus.CONFLICT,
            "The request conflicts with an existing resource"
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

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/dto/CreateShortLinkRequest.java
```java
package com.schwab.urlshortener.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/**
 * Request body for creating a short link. {@code alias} is optional; when omitted a code is
 * auto-generated. Jakarta's {@code @Pattern} treats {@code null} as valid, so a missing alias
 * passes validation and is handled by the service as "auto-generate".
 */
public record CreateShortLinkRequest(
    @NotBlank(message = "longUrl must not be blank")
    @Pattern(regexp = "^https?://\\S+$", message = "longUrl must be a valid http(s) URL")
    String longUrl,

    @Pattern(regexp = "^[A-Za-z0-9_-]{3,32}$", message = "alias must match ^[A-Za-z0-9_-]{3,32}$")
    String alias
) {
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/service/IdempotencyService.java
```java
package com.schwab.urlshortener.service;

import com.schwab.urlshortener.config.ShortenerProperties;
import com.schwab.urlshortener.dto.CreateShortLinkRequest;
import com.schwab.urlshortener.exception.IdempotencyKeyConflictException;
import com.schwab.urlshortener.model.IdempotencyKeyRecord;
import com.schwab.urlshortener.repository.IdempotencyKeyRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;

/**
 * Owns idempotency-key lookup, fingerprinting, TTL enforcement, and the create-or-refresh write
 * of {@link IdempotencyKeyRecord}. Keeping the reads and writes for this region in one class
 * means eviction/refresh on expiry cannot be forgotten by a caller elsewhere. Expiry is enforced
 * purely by comparing the stored timestamp plus the configured TTL against the current time at
 * lookup; there is no background purge.
 */
@Service
public class IdempotencyService {

    private final IdempotencyKeyRepository repository;
    private final ShortenerProperties properties;

    public IdempotencyService(IdempotencyKeyRepository repository, ShortenerProperties properties) {
        this.repository = repository;
        this.properties = properties;
    }

    /**
     * Looks up a previously recorded idempotency key for the given request.
     *
     * @return the id of the short link created by the original request, if this exact key and
     *         body were already processed within the TTL window; empty if the key has not been
     *         seen before or its record has expired
     * @throws IdempotencyKeyConflictException if the key is still within its TTL window but was
     *         recorded against a request body with a different fingerprint
     */
    @Transactional(readOnly = true)
    public Optional<Long> findCachedShortLinkId(String key, CreateShortLinkRequest request) {
        Optional<IdempotencyKeyRecord> existing = repository.findByKey(key);
        if (existing.isEmpty()) {
            return Optional.empty();
        }

        IdempotencyKeyRecord record = existing.get();
        if (isExpired(record)) {
            return Optional.empty();
        }

        String fingerprint = fingerprint(request);
        if (!record.getFingerprint().equals(fingerprint)) {
            throw new IdempotencyKeyConflictException(key);
        }
        return Optional.of(record.getShortLinkId());
    }

    /**
     * Records that {@code key} now maps to {@code shortLinkId} for the given request body. If a
     * record already exists for this key (necessarily expired, since a valid one would have
     * short-circuited via {@link #findCachedShortLinkId}), it is updated in place rather than
     * inserted as a second row, since {@code key} is unique.
     */
    @Transactional
    public void record(String key, CreateShortLinkRequest request, Long shortLinkId) {
        String fingerprint = fingerprint(request);
        Instant now = Instant.now();
        Optional<IdempotencyKeyRecord> existing = repository.findByKey(key);
        if (existing.isPresent()) {
            existing.get().refresh(fingerprint, shortLinkId, now);
            repository.save(existing.get());
        } else {
            repository.save(new IdempotencyKeyRecord(key, fingerprint, shortLinkId, now));
        }
    }

    private boolean isExpired(IdempotencyKeyRecord record) {
        Instant expiresAt = record.getCreatedAt().plus(Duration.ofHours(properties.idempotencyKeyTtlHours()));
        return expiresAt.isBefore(Instant.now());
    }

    private String fingerprint(CreateShortLinkRequest request) {
        String canonical = canonicalize(request);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not available", e);
        }
    }

    private String canonicalize(CreateShortLinkRequest request) {
        String longUrl = request.longUrl() == null ? "" : request.longUrl().trim();
        String alias = request.alias() == null ? "" : request.alias().trim();
        return "longUrl=" + longUrl + "&alias=" + alias;
    }
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/service/ShortLinkService.java
```java
package com.schwab.urlshortener.service;

import com.schwab.urlshortener.config.ShortenerProperties;
import com.schwab.urlshortener.dto.CreateShortLinkRequest;
import com.schwab.urlshortener.dto.ShortLinkResponse;
import com.schwab.urlshortener.exception.AliasAlreadyInUseException;
import com.schwab.urlshortener.exception.ReservedAliasException;
import com.schwab.urlshortener.exception.ShortLinkNotFoundException;
import com.schwab.urlshortener.model.ShortLink;
import com.schwab.urlshortener.repository.ShortLinkRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;

/**
 * Owns the behaviour and transaction boundaries for creating and resolving short links.
 */
@Service
public class ShortLinkService {

    private final ShortLinkRepository repository;
    private final CodeGeneratorService codeGenerator;
    private final IdempotencyService idempotencyService;
    private final ShortenerProperties properties;

    public ShortLinkService(
        ShortLinkRepository repository,
        CodeGeneratorService codeGenerator,
        IdempotencyService idempotencyService,
        ShortenerProperties properties
    ) {
        this.repository = repository;
        this.codeGenerator = codeGenerator;
        this.idempotencyService = idempotencyService;
        this.properties = properties;
    }

    /**
     * Creates a short link for the given request, using the caller-supplied alias when present
     * or an auto-generated code otherwise. When {@code idempotencyKey} is non-blank and matches
     * a prior, non-expired request with an identical (normalized) body, the previously created
     * link is returned instead of creating a new one.
     *
     * @throws ReservedAliasException if the supplied alias is on the reserved list
     * @throws AliasAlreadyInUseException if the supplied alias is already bound to a link
     * @throws com.schwab.urlshortener.exception.IdempotencyKeyConflictException if the supplied
     *         idempotency key is still valid but was previously used with a different body
     * @throws com.schwab.urlshortener.exception.CodeGenerationException if no alias is supplied
     *         and a unique code cannot be produced within the configured number of attempts
     */
    @Transactional
    public ShortLinkResponse createShortLink(CreateShortLinkRequest request, String idempotencyKey) {
        if (hasIdempotencyKey(idempotencyKey)) {
            Optional<Long> cachedLinkId = idempotencyService.findCachedShortLinkId(idempotencyKey, request);
            if (cachedLinkId.isPresent()) {
                return toResponse(fetchById(cachedLinkId.get()));
            }
        }

        String code = resolveCode(request.alias());
        ShortLink saved = repository.save(new ShortLink(code, request.longUrl(), Instant.now()));

        if (hasIdempotencyKey(idempotencyKey)) {
            idempotencyService.record(idempotencyKey, request, saved.getId());
        }

        return toResponse(saved);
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

    private boolean hasIdempotencyKey(String idempotencyKey) {
        return idempotencyKey != null && !idempotencyKey.isBlank();
    }

    private String resolveCode(String alias) {
        if (alias == null) {
            return codeGenerator.generateUniqueCode();
        }
        if (properties.reservedAliases().contains(alias)) {
            throw new ReservedAliasException(alias);
        }
        if (repository.existsByCode(alias)) {
            throw new AliasAlreadyInUseException(alias);
        }
        return alias;
    }

    private ShortLink fetchById(Long id) {
        // An idempotency record pointing at a missing link indicates data corruption, not a
        // normal "not found" outcome a caller can act on, so this is deliberately not mapped
        // to a domain exception with an HTTP status.
        return repository.findById(id)
            .orElseThrow(() -> new IllegalStateException(
                "Idempotency record references short link id " + id + " which no longer exists"));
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
        @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey
    ) {
        ShortLinkResponse response = shortLinkService.createShortLink(request, idempotencyKey);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }
}
```

## Migration Notes
This change is purely additive. It introduces one new table, `idempotency_key`, with columns `id` (identity PK), `idempotency_key` (unique, length 255), `fingerprint` (length 64), `short_link_id` (plain FK, no constraint/relationship mapping), and `created_at`; `ddl-auto: update` will create it alongside the existing `short_link` table with no change to that table. Two new configuration keys are introduced under the existing `app.shortener` prefix and are not yet present in `application.yml`: `app.shortener.reserved-aliases` (defaults to `api, h2-console, actuator, error, favicon.ico` when absent) and `app.shortener.idempotency-key-ttl-hours` (defaults to `24` when absent or non-positive). Both have safe in-code defaults via the record's compact constructor, so their absence from `application.yml` is not a startup failure; operators may add them explicitly to override the defaults. No existing column, table, or configuration key is altered or removed.

## Rollback Plan
Revert the changed files to their previous versions listed in EXISTING_SOURCE (`CreateShortLinkRequest`, `ShortLinkService`, `ShortLinkController`, `GlobalExceptionHandler`, `ShortenerProperties`) and delete the newly added files (`IdempotencyKeyRecord`, `IdempotencyKeyRepository`, `IdempotencyService`, `ReservedAliasException`, `AliasAlreadyInUseException`, `IdempotencyKeyConflictException`). Since `ddl-auto: update` never drops tables, the `idempotency_key` table will remain in the in-memory H2 schema after rollback but is simply unused and harmless; it is recreated fresh on every restart since H2 is in-memory, so no manual cleanup step is required in this environment. No data migration is needed in either direction.

## Open Questions
NONE