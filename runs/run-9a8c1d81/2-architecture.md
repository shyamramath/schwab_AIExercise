## Impacted Components

All components below are new; this is the first capability built into an empty module (only `.gitkeep` exists under `main/java`).

- `com.schwab.urlshortener.UrlShortenerApplication` — new `@SpringBootApplication` entry point.
- `com.schwab.urlshortener.config.ShortenerProperties` — new `@ConfigurationProperties(prefix = "app.shortener")` record binding `base-url`, `code-length`, `code-generation-max-attempts`.
- `com.schwab.urlshortener.model.ShortLink` — new JPA entity for the `short_link` table (`id`, `code`, `longUrl`, `createdAt`).
- `com.schwab.urlshortener.repository.ShortLinkRepository` — new Spring Data interface, `Optional<ShortLink> findByCode(String code)`, `boolean existsByCode(String code)`.
- `com.schwab.urlshortener.service.CodeGenerator` — new component generating random base62 codes of configured length.
- `com.schwab.urlshortener.service.LinkService` — new service: `createLink(String longUrl)`, `resolveLink(String code)`.
- `com.schwab.urlshortener.dto.CreateLinkRequest`, `com.schwab.urlshortener.dto.LinkResponse` — new validated request/response records.
- `com.schwab.urlshortener.controller.LinkController` — new controller, `POST /api/v1/links`.
- `com.schwab.urlshortener.controller.RedirectController` — new controller, `GET /{code}`.
- `com.schwab.urlshortener.exception.UrlNotFoundException`, `com.schwab.urlshortener.exception.CodeGenerationException`, `com.schwab.urlshortener.exception.GlobalExceptionHandler` — new domain exceptions and `@RestControllerAdvice`.

## Design

**Configuration**
```java
@ConfigurationProperties(prefix = "app.shortener")
public record ShortenerProperties(
    @DefaultValue("http://localhost:8080") String baseUrl,
    @DefaultValue("7") int codeLength,
    @DefaultValue("5") int codeGenerationMaxAttempts) {}
```
Enabled via `@EnableConfigurationProperties` (or `@ConfigurationPropertiesScan`) on the application class — no `@Value` anywhere, no missing-property NPEs.

**Entity**
```java
@Entity
@Table(name = "short_link", indexes = @Index(name = "idx_short_link_code", columnList = "code", unique = true))
public class ShortLink {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @Column(nullable = false, unique = true, length = 16) private String code;
    @Column(nullable = false, length = 2048) private String longUrl;
    @Column(nullable = false) private Instant createdAt;
    protected ShortLink() {}
    public ShortLink(String code, String longUrl, Instant createdAt) { ... }
    // getters only, no setters — entity is immutable after construction
}
```

**Repository**
```java
public interface ShortLinkRepository extends JpaRepository<ShortLink, Long> {
    Optional<ShortLink> findByCode(String code);
    boolean existsByCode(String code);
}
```

**Code generation**
```java
@Component
public class CodeGenerator {
    public String generate(int length) { ... } // SecureRandom over [A-Za-z0-9]
}
```

**Service**
```java
@Service
public class LinkService {
    LinkService(ShortLinkRepository repository, CodeGenerator codeGenerator, ShortenerProperties properties) { ... }

    @Transactional
    public ShortLink createLink(String longUrl) {
        for (int attempt = 0; attempt < properties.codeGenerationMaxAttempts(); attempt++) {
            String candidate = codeGenerator.generate(properties.codeLength());
            if (!repository.existsByCode(candidate)) {
                try {
                    return repository.save(new ShortLink(candidate, longUrl, Instant.now()));
                } catch (DataIntegrityViolationException raceLoss) {
                    // unique-constraint race from a concurrent writer; retry with a new candidate
                }
            }
        }
        throw new CodeGenerationException(properties.codeGenerationMaxAttempts());
    }

    @Transactional(readOnly = true)
    public ShortLink resolveLink(String code) {
        return repository.findByCode(code).orElseThrow(() -> new UrlNotFoundException(code));
    }
}
```
The `existsByCode`-then-`save` check is an optimistic fast path; the DB unique index on `code` is the real guarantee, and the caught `DataIntegrityViolationException` (not logged-and-rethrown, but explicitly retried) handles the narrow concurrent-collision window.

**DTOs**
```java
public record CreateLinkRequest(
    @NotBlank @Size(max = 2048)
    @Pattern(regexp = "^https?://.+") String longUrl) {}

public record LinkResponse(String code, String shortUrl, String longUrl, Instant createdAt) {}
```

**Controllers** (HTTP-only, mapping delegated to a private static mapper method, no business logic):
```java
@RestController
@RequestMapping("/api/v1/links")
public class LinkController {
    LinkController(LinkService linkService, ShortenerProperties properties) { ... }

    @PostMapping
    public ResponseEntity<LinkResponse> create(@Valid @RequestBody CreateLinkRequest request) {
        ShortLink link = linkService.createLink(request.longUrl());
        return ResponseEntity.status(HttpStatus.CREATED).body(toResponse(link, properties.baseUrl()));
    }
}

@RestController
public class RedirectController {
    RedirectController(LinkService linkService) { ... }

    @GetMapping("/{code}")
    public ResponseEntity<Void> redirect(@PathVariable String code) {
        ShortLink link = linkService.resolveLink(code);
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(link.getLongUrl())).build();
    }
}
```

**Exceptions**
```java
public class UrlNotFoundException extends RuntimeException { public UrlNotFoundException(String code) { ... } }
public class CodeGenerationException extends RuntimeException { public CodeGenerationException(int attempts) { ... } }

@RestControllerAdvice
public class GlobalExceptionHandler {
    @ExceptionHandler(UrlNotFoundException.class)       // 404
    @ExceptionHandler(CodeGenerationException.class)    // 500
    @ExceptionHandler(MethodArgumentNotValidException.class) // 400, field errors in detail
}
```
Each handler builds a `ProblemDetail` via `ProblemDetail.forStatusAndDetail(...)`, setting `title` and, for validation failures, the offending field names.

## Risks & Trade-offs

- **Collision-retry code generation degrades as the table grows.** Random base62 over `code-length=7` has a large keyspace today, but there is no guarantee against future growth increasing collision rate; the design accepts bounded retries (`code-generation-max-attempts`) and a hard failure (500) over a sequential/counter-based scheme, trading long-term scalability for simplicity and statelessness now.
- **`existsByCode` + `save` is check-then-act, not atomic.** Two concurrent requests could pass the existence check for the same code before either writes. The DB unique index plus a caught-and-retried `DataIntegrityViolationException` closes this gap, but it adds a code path that is easy to omit in future refactors if someone "simplifies" `createLink`.
- **Strict `@Pattern` URL validation trades completeness for simplicity.** It accepts well-formed `http(s)://...` strings but will reject some technically valid absolute URLs (unusual schemes, IDN edge cases); this is a conventional, reversible default per the assumptions, not a considered URL-spec implementation.
- **302 redirect on every resolve means no HTTP-level caching of the redirect itself**, so every visit is a DB read. This is deliberate (keeps analytics/click counts accurate later) but means the "redirect is the hot path" constraint is currently satisfied only by query cheapness (`findByCode` on a unique indexed column), not by response caching — that is explicitly deferred to capability 5.

## Open Questions

NONE

## Approval Note

This design is ready for human sign-off before implementation.