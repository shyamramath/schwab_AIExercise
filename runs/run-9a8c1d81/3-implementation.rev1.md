## Change Summary

This change implements the foundational URL-shortening capability for `urlshortener`: a `POST /api/v1/links` endpoint that creates a short code for a long URL, and a `GET /{code}` endpoint that issues a 302 redirect to the original URL. It adds the Spring Boot entry point, the `ShortLink` JPA entity and its repository, code generation and link-creation/resolution service logic, request/response DTOs with Bean Validation, and a `@RestControllerAdvice` mapping domain exceptions to `ProblemDetail`. This revision corrects the rejected design flaw: the previous approach caught `DataIntegrityViolationException` inside the same `@Transactional` method doing the retry loop, which Spring marks rollback-only on the first exception, making every subsequent attempt fail with `UnexpectedRollbackException`. The fix introduces a package-private collaborator, `ShortLinkWriter`, whose single-candidate persist attempt runs in its own `REQUIRES_NEW` transaction; `LinkService.createLink` itself holds no transaction and simply loops over independent attempts, so a collision in one attempt cannot poison the next.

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

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/config/ShortenerProperties.java
```java
package com.schwab.urlshortener.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Binds the {@code app.shortener.*} configuration keys. Every field has a
 * default so a missing key never surfaces as a NullPointerException at
 * first use.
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

/**
 * A persisted short link: a unique code mapped to a long URL. Immutable
 * after construction - there is no application reason to mutate a link
 * once it resolves, and constraints require an existing code to keep
 * resolving forever.
 */
@Entity
@Table(
        name = "short_link",
        indexes = @Index(name = "idx_short_link_code", columnList = "code", unique = true))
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
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("code must not be blank");
        }
        if (longUrl == null || longUrl.isBlank()) {
            throw new IllegalArgumentException("longUrl must not be blank");
        }
        if (createdAt == null) {
            throw new IllegalArgumentException("createdAt must not be null");
        }
        this.code = code;
        this.longUrl = longUrl;
        this.createdAt = createdAt;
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
 * Generates random base62 short codes. Uniqueness is the caller's
 * responsibility - this class only produces candidates.
 */
@Component
public class CodeGenerator {

    private static final String ALPHABET =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";

    private final SecureRandom random = new SecureRandom();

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

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/service/ShortLinkWriter.java
```java
package com.schwab.urlshortener.service;

import com.schwab.urlshortener.model.ShortLink;
import com.schwab.urlshortener.repository.ShortLinkRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;

/**
 * Persists a single short-code candidate in its own transaction.
 *
 * <p>Each attempt must commit or discard independently: if a collision
 * (existing code, or a unique-constraint race from a concurrent writer) were
 * caught inside the same transaction as the retry loop, Spring would already
 * have marked that transaction rollback-only, and the next attempt's commit
 * would fail with {@code UnexpectedRollbackException} even though it wrote a
 * distinct, valid row. Running every attempt with {@code REQUIRES_NEW}
 * isolates failures to the attempt that caused them.
 */
@Component
class ShortLinkWriter {

    private final ShortLinkRepository repository;

    ShortLinkWriter(ShortLinkRepository repository) {
        this.repository = repository;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<ShortLink> trySave(String code, String longUrl, Instant createdAt) {
        if (repository.existsByCode(code)) {
            return Optional.empty();
        }
        try {
            return Optional.of(repository.save(new ShortLink(code, longUrl, createdAt)));
        } catch (DataIntegrityViolationException raceLoss) {
            return Optional.empty();
        }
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
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;

@Service
public class LinkService {

    private final ShortLinkRepository repository;
    private final CodeGenerator codeGenerator;
    private final ShortLinkWriter writer;
    private final ShortenerProperties properties;

    LinkService(ShortLinkRepository repository,
                CodeGenerator codeGenerator,
                ShortLinkWriter writer,
                ShortenerProperties properties) {
        this.repository = repository;
        this.codeGenerator = codeGenerator;
        this.writer = writer;
        this.properties = properties;
    }

    /**
     * Generates a unique short code for {@code longUrl} and persists it.
     * Each attempt runs and commits (or is discarded) in its own
     * transaction via {@link ShortLinkWriter}, so a collision on one
     * attempt never prevents a later attempt from succeeding.
     *
     * @throws CodeGenerationException if no unique code is found within
     *         {@code app.shortener.code-generation-max-attempts} attempts
     */
    public ShortLink createLink(String longUrl) {
        int maxAttempts = properties.codeGenerationMaxAttempts();
        Instant createdAt = Instant.now();
        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            String candidate = codeGenerator.generate(properties.codeLength());
            Optional<ShortLink> saved = writer.trySave(candidate, longUrl, createdAt);
            if (saved.isPresent()) {
                return saved.get();
            }
        }
        throw new CodeGenerationException(maxAttempts);
    }

    /**
     * Resolves a short code to its stored link.
     *
     * @throws UrlNotFoundException if no link exists for {@code code}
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

public record CreateLinkRequest(
        @NotBlank
        @Size(max = 2048)
        @Pattern(regexp = "^https?://.+", message = "must be an absolute http(s) URL")
        String longUrl) {
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/dto/LinkResponse.java
```java
package com.schwab.urlshortener.dto;

import java.time.Instant;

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

    LinkController(LinkService linkService, ShortenerProperties properties) {
        this.linkService = linkService;
        this.properties = properties;
    }

    @PostMapping
    public ResponseEntity<LinkResponse> create(@Valid @RequestBody CreateLinkRequest request) {
        ShortLink link = linkService.createLink(request.longUrl());
        return ResponseEntity.status(HttpStatus.CREATED).body(toResponse(link));
    }

    private LinkResponse toResponse(ShortLink link) {
        String shortUrl = properties.baseUrl() + "/" + link.getCode();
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

    RedirectController(LinkService linkService) {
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

public class UrlNotFoundException extends RuntimeException {

    public UrlNotFoundException(String code) {
        super("No short link found for code '%s'".formatted(code));
    }
}
```

### FILE: urlshortener/src/main/java/com/schwab/urlshortener/exception/CodeGenerationException.java
```java
package com.schwab.urlshortener.exception;

public class CodeGenerationException extends RuntimeException {

    public CodeGenerationException(int attempts) {
        super("Failed to generate a unique short code after %d attempts".formatted(attempts));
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

@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(UrlNotFoundException.class)
    public ProblemDetail handleUrlNotFound(UrlNotFoundException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
        problem.setTitle("Short link not found");
        return problem;
    }

    @ExceptionHandler(CodeGenerationException.class)
    public ProblemDetail handleCodeGeneration(CodeGenerationException ex) {
        ProblemDetail problem =
                ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, ex.getMessage());
        problem.setTitle("Short code generation failed");
        return problem;
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ProblemDetail handleValidation(MethodArgumentNotValidException ex) {
        String fields = ex.getBindingResult().getFieldErrors().stream()
                .map(FieldError::getField)
                .collect(Collectors.joining(", "));
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.BAD_REQUEST, "Validation failed for field(s): %s".formatted(fields));
        problem.setTitle("Invalid request");
        return problem;
    }
}
```

## Migration Notes

This change is purely additive. It introduces one new table, `short_link` (`id` identity PK, `code` unique indexed varchar(16), `long_url` varchar(2048), `created_at` timestamp), created automatically by Hibernate's `ddl-auto: update` against the in-memory H2 datasource already configured in `application.yml`. No existing table, column, or row is touched — there is nothing to migrate from, since this is the first capability built into the module. No new configuration keys are introduced; the code binds only to the already-seeded `app.shortener.base-url`, `app.shortener.code-length`, and `app.shortener.code-generation-max-attempts`.

## Rollback Plan

Revert the commit introducing these files. Since persistence is in-memory H2 re-created on each application start (`ddl-auto: update` against a fresh in-memory instance), there is no persisted data to reconcile — removing the classes removes the `short_link` table definition on the next restart with no data-loss concern. No destructive schema operation is involved in either direction.

## Open Questions

NONE