## Change Summary

This change implements the complete core URL-shortening capability for `urlshortener` from an empty source tree: the Spring Boot entry point; the `ShortLink` JPA entity and its repository; a `ShortenerProperties` configuration record bound to `app.shortener.*` with fail-fast validation; a `CodeGeneratorService` that produces unique base62 codes bounded by the configured max attempts; a `ShortLinkService` owning the create/resolve transaction boundaries; two controllers (`POST /api/v1/links` to create, `GET /{code}` to redirect); validated request/response DTOs; and domain exceptions mapped to RFC 7807 `ProblemDetail` via a single `@RestControllerAdvice`. The code follows the approved design exactly, establishing the controller → service → repository layering, constructor injection, and additive-only schema that later capabilities (aliases, expiry, analytics, rate limiting) will build on.

## Changed Files

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/UrlShortenerApplication.java
```java
package com.schwab.urlshortener;

import com.schwab.urlshortener.config.ShortenerProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(ShortenerProperties.class)
public class UrlShortenerApplication {

    public static void main(String[] args) {
        SpringApplication.run(UrlShortenerApplication.class, args);
    }
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/model/ShortLink.java
```java
package com.schwab.urlshortener.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.Objects;

/**
 * A persisted mapping from a unique short code to the long URL it resolves to.
 * Immutable after creation: a short link's code and target never change once minted.
 */
@Entity
@Table(
    name = "short_link",
    indexes = @Index(name = "idx_short_link_code", columnList = "code", unique = true)
)
public class ShortLink {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "code", nullable = false, unique = true, length = 32)
    private String code;

    @Lob
    @Column(name = "long_url", nullable = false)
    private String longUrl;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected ShortLink() {
        // required by JPA; not for application use
    }

    public ShortLink(String code, String longUrl, Instant createdAt) {
        this.code = Objects.requireNonNull(code, "code must not be null");
        this.longUrl = Objects.requireNonNull(longUrl, "longUrl must not be null");
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt must not be null");
    }

    public Long getId() {
        return id;
    }

    public String getCode() {
        return code;
    }

    public String getLongUrl() {
        return longUrl;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/repository/ShortLinkRepository.java
```java
package com.schwab.urlshortener.repository;

import com.schwab.urlshortener.model.ShortLink;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface ShortLinkRepository extends JpaRepository<ShortLink, Long> {

    Optional<ShortLink> findByCode(String code);

    boolean existsByCode(String code);
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/config/ShortenerProperties.java
```java
package com.schwab.urlshortener.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Binds {@code app.shortener.*} configuration. Every field is validated in the compact
 * constructor so a missing or invalid value fails application startup rather than surfacing
 * as a null-pointer or silent misbehaviour on first request.
 */
@ConfigurationProperties(prefix = "app.shortener")
public record ShortenerProperties(
    String baseUrl,
    int codeLength,
    int codeGenerationMaxAttempts
) {

    public ShortenerProperties {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalStateException("app.shortener.base-url must be set");
        }
        if (codeLength <= 0) {
            throw new IllegalStateException("app.shortener.code-length must be positive");
        }
        if (codeGenerationMaxAttempts <= 0) {
            throw new IllegalStateException("app.shortener.code-generation-max-attempts must be positive");
        }
    }
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/dto/CreateShortLinkRequest.java
```java
package com.schwab.urlshortener.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record CreateShortLinkRequest(
    @NotBlank(message = "longUrl must not be blank")
    @Pattern(regexp = "^https?://\\S+$", message = "longUrl must be a valid http(s) URL")
    String longUrl
) {
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/dto/ShortLinkResponse.java
```java
package com.schwab.urlshortener.dto;

import java.time.Instant;

public record ShortLinkResponse(
    String code,
    String shortUrl,
    String longUrl,
    Instant createdAt
) {
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/exception/ShortLinkNotFoundException.java
```java
package com.schwab.urlshortener.exception;

/**
 * Raised when a requested short code has no corresponding stored link.
 */
public class ShortLinkNotFoundException extends RuntimeException {

    public ShortLinkNotFoundException(String code) {
        super("No short link found for code: " + code);
    }
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/exception/CodeGenerationException.java
```java
package com.schwab.urlshortener.exception;

/**
 * Raised when a unique short code could not be generated within the configured
 * number of attempts.
 */
public class CodeGenerationException extends RuntimeException {

    public CodeGenerationException(String message) {
        super(message);
    }
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/exception/GlobalExceptionHandler.java
```java
package com.schwab.urlshortener.exception;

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

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ProblemDetail handleValidation(MethodArgumentNotValidException ex) {
        String detail = ex.getBindingResult().getFieldErrors().stream()
            .map(fieldError -> fieldError.getField() + ": " + fieldError.getDefaultMessage())
            .collect(Collectors.joining("; "));
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, detail);
    }
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/service/CodeGeneratorService.java
```java
package com.schwab.urlshortener.service;

import com.schwab.urlshortener.config.ShortenerProperties;
import com.schwab.urlshortener.exception.CodeGenerationException;
import com.schwab.urlshortener.repository.ShortLinkRepository;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;

/**
 * Generates random base62 short codes and verifies uniqueness against the repository.
 * The existence check is an optimization to avoid failed inserts under the common case;
 * the database's unique constraint on {@code code} remains the actual safety net against
 * a collision race.
 */
@Service
public class CodeGeneratorService {

    private static final String ALPHABET =
        "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";

    private final ShortLinkRepository repository;
    private final ShortenerProperties properties;
    private final SecureRandom random = new SecureRandom();

    public CodeGeneratorService(ShortLinkRepository repository, ShortenerProperties properties) {
        this.repository = repository;
        this.properties = properties;
    }

    /**
     * Produces a code not currently in use, trying up to
     * {@code app.shortener.code-generation-max-attempts} random candidates.
     *
     * @throws CodeGenerationException if every attempt collides with an existing code
     */
    public String generateUniqueCode() {
        int maxAttempts = properties.codeGenerationMaxAttempts();
        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            String candidate = randomCode(properties.codeLength());
            if (!repository.existsByCode(candidate)) {
                return candidate;
            }
        }
        throw new CodeGenerationException(
            "Unable to generate a unique code after " + maxAttempts + " attempts");
    }

    private String randomCode(int length) {
        StringBuilder builder = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            builder.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return builder.toString();
    }
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/service/ShortLinkService.java
```java
package com.schwab.urlshortener.service;

import com.schwab.urlshortener.config.ShortenerProperties;
import com.schwab.urlshortener.dto.CreateShortLinkRequest;
import com.schwab.urlshortener.dto.ShortLinkResponse;
import com.schwab.urlshortener.exception.ShortLinkNotFoundException;
import com.schwab.urlshortener.model.ShortLink;
import com.schwab.urlshortener.repository.ShortLinkRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

/**
 * Owns the behaviour and transaction boundaries for creating and resolving short links.
 */
@Service
public class ShortLinkService {

    private final ShortLinkRepository repository;
    private final CodeGeneratorService codeGenerator;
    private final ShortenerProperties properties;

    public ShortLinkService(
        ShortLinkRepository repository,
        CodeGeneratorService codeGenerator,
        ShortenerProperties properties
    ) {
        this.repository = repository;
        this.codeGenerator = codeGenerator;
        this.properties = properties;
    }

    /**
     * Generates a unique code for the given long URL and persists the mapping.
     *
     * @throws com.schwab.urlshortener.exception.CodeGenerationException if a unique code
     *         cannot be produced within the configured number of attempts
     */
    @Transactional
    public ShortLinkResponse createShortLink(CreateShortLinkRequest request) {
        String code = codeGenerator.generateUniqueCode();
        ShortLink saved = repository.save(new ShortLink(code, request.longUrl(), Instant.now()));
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
    public ResponseEntity<ShortLinkResponse> create(@Valid @RequestBody CreateShortLinkRequest request) {
        ShortLinkResponse response = shortLinkService.createShortLink(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/controller/RedirectController.java
```java
package com.schwab.urlshortener.controller;

import com.schwab.urlshortener.service.ShortLinkService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

import java.net.URI;

/**
 * Plain controller (not a REST controller) since this endpoint returns no body,
 * only a redirect status and a Location header.
 */
@Controller
public class RedirectController {

    private final ShortLinkService shortLinkService;

    public RedirectController(ShortLinkService shortLinkService) {
        this.shortLinkService = shortLinkService;
    }

    @GetMapping("/{code}")
    public ResponseEntity<Void> redirect(@PathVariable String code) {
        String longUrl = shortLinkService.resolve(code);
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(longUrl)).build();
    }
}
```

## Migration Notes

This change is purely additive. It introduces one new table, `short_link`, with columns `id` (identity primary key), `code` (unique, indexed, non-null, max length 32), `long_url` (non-null, stored as `@Lob`), and `created_at` (non-null `Instant`). With `spring.datasource` pointed at in-memory H2 and `ddl-auto: update`, the table and its unique index are created automatically on startup; there are no existing rows or existing schema to reconcile, so no data can be lost. No new keys are read from `application.yml` beyond the ones already documented (`app.shortener.base-url`, `app.shortener.code-length`, `app.shortener.code-generation-max-attempts`); no new dependencies were introduced.

## Rollback Plan

Revert the commit introducing these files. Since the `short_link` table is newly created by this change and no other capability depends on it yet, dropping the module's generated schema (simply restarting against a fresh in-memory H2 instance, which happens automatically) fully reverts the change with no data-migration concerns. No other part of the system references these classes, so removal is isolated.

## Open Questions

NONE