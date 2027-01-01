## Change Summary
This change implements the core URL-shortening capability from scratch: a Spring Boot application entry point, a `ShortLink` JPA entity with a unique indexed `code` column, a Spring Data repository, a `CodeGenerator` producing base62 codes, a `LinkService` that creates links (with collision-retry and race-safe persistence) and resolves them, validated request/response DTOs, two controllers (`POST /api/v1/links` and `GET /{code}`), and a centralized `GlobalExceptionHandler` mapping domain exceptions to RFC 7807 `ProblemDetail` responses. All configuration is bound via `ShortenerProperties`, a `@ConfigurationProperties` record with defaults matching `application.yml`, activated through `@ConfigurationPropertiesScan` on the application class. This establishes the full controller → service → repository layering and package structure that later capabilities (aliases, expiry, analytics, rate limiting) will build on.

## Changed Files

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/UrlShortenerApplication.java
```java
package com.schwab.urlshortener;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class UrlShortenerApplication {

    public static void main(String[] args) {
        SpringApplication.run(UrlShortenerApplication.class, args);
    }
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/config/ShortenerProperties.java
```java
package com.schwab.urlshortener.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Binds the {@code app.shortener.*} configuration keys. Every field has a default so a missing
 * key surfaces as the documented default rather than a {@code NullPointerException} at first use.
 */
@ConfigurationProperties(prefix = "app.shortener")
public record ShortenerProperties(
        @DefaultValue("http://localhost:8080") String baseUrl,
        @DefaultValue("7") int codeLength,
        @DefaultValue("5") int codeGenerationMaxAttempts) {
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
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.Objects;

/**
 * A persisted short link: a unique code mapped to a long URL. Immutable after construction -
 * the code is the resource's identity and must never change once assigned.
 */
@Entity
@Table(name = "short_link", indexes = @Index(name = "idx_short_link_code", columnList = "code", unique = true))
public class ShortLink {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 16)
    private String code;

    @Column(name = "long_url", nullable = false, length = 2048)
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

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/service/CodeGenerator.java
```java
package com.schwab.urlshortener.service;

import org.springframework.stereotype.Component;

import java.security.SecureRandom;

/**
 * Generates random base62 short codes. Uses {@link SecureRandom} rather than a hand-rolled
 * generator, per the platform's guidance on never hand-rolling randomness for identifiers.
 */
@Component
public class CodeGenerator {

    private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";

    private final SecureRandom random = new SecureRandom();

    /**
     * Produces a random code of the given length drawn from the base62 alphabet.
     *
     * @param length the number of characters to generate; must be positive
     * @return a new random code, never blank
     */
    public String generate(int length) {
        if (length <= 0) {
            throw new IllegalArgumentException("length must be positive");
        }
        StringBuilder code = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            code.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return code.toString();
    }
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/service/LinkService.java
```java
package com.schwab.urlshortener.service;

import com.schwab.urlshortener.config.ShortenerProperties;
import com.schwab.urlshortener.exception.CodeGenerationException;
import com.schwab.urlshortener.exception.UrlNotFoundException;
import com.schwab.urlshortener.model.ShortLink;
import com.schwab.urlshortener.repository.ShortLinkRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

/**
 * Owns creation and resolution of short links: code generation with collision retry, and
 * lookup by code.
 */
@Service
public class LinkService {

    private final ShortLinkRepository repository;
    private final CodeGenerator codeGenerator;
    private final ShortenerProperties properties;

    public LinkService(ShortLinkRepository repository, CodeGenerator codeGenerator, ShortenerProperties properties) {
        this.repository = repository;
        this.codeGenerator = codeGenerator;
        this.properties = properties;
    }

    /**
     * Creates a new short link for the given long URL. Generates a random code, retrying on
     * collision up to {@code app.shortener.code-generation-max-attempts} times.
     *
     * @param longUrl the validated, absolute http(s) URL to redirect to
     * @return the persisted {@link ShortLink}
     * @throws CodeGenerationException if no unique code could be generated within the configured
     *                                  number of attempts
     */
    @Transactional
    public ShortLink createLink(String longUrl) {
        int maxAttempts = properties.codeGenerationMaxAttempts();
        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            String candidate = codeGenerator.generate(properties.codeLength());
            if (repository.existsByCode(candidate)) {
                continue;
            }
            try {
                return repository.save(new ShortLink(candidate, longUrl, Instant.now()));
            } catch (DataIntegrityViolationException raceLoss) {
                // a concurrent writer claimed this code between the existence check and the
                // save; retry with a fresh candidate rather than failing the caller's request.
            }
        }
        throw new CodeGenerationException(maxAttempts);
    }

    /**
     * Resolves a short code to its short link.
     *
     * @param code the short code to look up
     * @return the matching {@link ShortLink}
     * @throws UrlNotFoundException if no link exists for the given code
     */
    @Transactional(readOnly = true)
    public ShortLink resolveLink(String code) {
        return repository.findByCode(code).orElseThrow(() -> new UrlNotFoundException(code));
    }
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/dto/CreateLinkRequest.java
```java
package com.schwab.urlshortener.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Request body for creating a short link. {@code longUrl} must be a non-blank, absolute
 * {@code http} or {@code https} URL.
 */
public record CreateLinkRequest(
        @NotBlank
        @Size(max = 2048)
        @Pattern(regexp = "^https?://.+", message = "must be an absolute http or https URL")
        String longUrl) {
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/dto/LinkResponse.java
```java
package com.schwab.urlshortener.dto;

import java.time.Instant;

/**
 * Response body returned after a short link is created.
 */
public record LinkResponse(String code, String shortUrl, String longUrl, Instant createdAt) {
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/controller/LinkController.java
```java
package com.schwab.urlshortener.controller;

import com.schwab.urlshortener.config.ShortenerProperties;
import com.schwab.urlshortener.dto.CreateLinkRequest;
import com.schwab.urlshortener.dto.LinkResponse;
import com.schwab.urlshortener.model.ShortLink;
import com.schwab.urlshortener.service.LinkService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/links")
public class LinkController {

    private final LinkService linkService;
    private final ShortenerProperties properties;

    public LinkController(LinkService linkService, ShortenerProperties properties) {
        this.linkService = linkService;
        this.properties = properties;
    }

    @PostMapping
    public ResponseEntity<LinkResponse> create(@Valid @RequestBody CreateLinkRequest request) {
        ShortLink link = linkService.createLink(request.longUrl());
        return ResponseEntity.status(HttpStatus.CREATED).body(toResponse(link, properties.baseUrl()));
    }

    private static LinkResponse toResponse(ShortLink link, String baseUrl) {
        String shortUrl = baseUrl + "/" + link.getCode();
        return new LinkResponse(link.getCode(), shortUrl, link.getLongUrl(), link.getCreatedAt());
    }
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/controller/RedirectController.java
```java
package com.schwab.urlshortener.controller;

import com.schwab.urlshortener.model.ShortLink;
import com.schwab.urlshortener.service.LinkService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;

@RestController
public class RedirectController {

    private final LinkService linkService;

    public RedirectController(LinkService linkService) {
        this.linkService = linkService;
    }

    @GetMapping("/{code}")
    public ResponseEntity<Void> redirect(@PathVariable String code) {
        ShortLink link = linkService.resolveLink(code);
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(link.getLongUrl())).build();
    }
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/exception/UrlNotFoundException.java
```java
package com.schwab.urlshortener.exception;

/**
 * Thrown when no short link exists for a given code.
 */
public class UrlNotFoundException extends RuntimeException {

    public UrlNotFoundException(String code) {
        super("No short link found for code: " + code);
    }
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/exception/CodeGenerationException.java
```java
package com.schwab.urlshortener.exception;

/**
 * Thrown when a unique short code could not be generated within the configured number of
 * attempts.
 */
public class CodeGenerationException extends RuntimeException {

    public CodeGenerationException(int attempts) {
        super("Unable to generate a unique short code after " + attempts + " attempts");
    }
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/exception/GlobalExceptionHandler.java
```java
package com.schwab.urlshortener.exception;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.stream.Collectors;

/**
 * Translates domain and validation exceptions into RFC 7807 {@link ProblemDetail} responses.
 * Services throw plain domain exceptions; only this class knows the HTTP mapping.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(UrlNotFoundException.class)
    public ProblemDetail handleUrlNotFound(UrlNotFoundException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
        problem.setTitle("Short link not found");
        return problem;
    }

    @ExceptionHandler(CodeGenerationException.class)
    public ProblemDetail handleCodeGenerationFailure(CodeGenerationException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, ex.getMessage());
        problem.setTitle("Short code generation failed");
        return problem;
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ProblemDetail handleValidationFailure(MethodArgumentNotValidException ex) {
        String fields = ex.getBindingResult().getFieldErrors().stream()
                .map(FieldError::getField)
                .collect(Collectors.joining(", "));
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.BAD_REQUEST, "Validation failed for field(s): " + fields);
        problem.setTitle("Invalid request");
        return problem;
    }
}
```

## Migration Notes
This change introduces the first schema: a new `short_link` table with columns `id` (identity primary key), `code` (unique, indexed, non-null, max length 16), `long_url` (non-null, max length 2048), and `created_at` (non-null timestamp). Because `ddl-auto: update` is in effect against in-memory H2, this table is created fresh on startup — there are no pre-existing rows to migrate, and no destructive operation is involved. The change is fully additive: no existing table or column is altered or removed. No new configuration keys are introduced; `ShortenerProperties` binds only to the already-seeded `app.shortener.base-url`, `app.shortener.code-length`, and `app.shortener.code-generation-max-attempts` keys, each with a default matching `application.yml` so the application cannot fail to start due to a missing value.

## Rollback Plan
Revert this commit. Since the `short_link` table is newly created by this change (via `ddl-auto: update` against in-memory H2, which is recreated on every restart), there is no persisted data to reconcile — removing the entity, repository, and associated classes and redeploying is sufficient. No other component depends on these classes yet, so no downstream changes are required.

## Open Questions
NONE