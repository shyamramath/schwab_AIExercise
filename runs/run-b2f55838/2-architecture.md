# Design Document — Core URL Shortening Capability

## Impacted Components

Since the source tree is empty (only `.gitkeep`), all components below are newly created under `com.schwab.urlshortener`.

- `UrlShortenerApplication` — new `@SpringBootApplication` entry point.
- `model.ShortLink` — new JPA entity: `id`, `code` (unique), `longUrl`, `createdAt`.
- `repository.ShortLinkRepository` — new Spring Data JPA interface with `findByCode(String code)` and `existsByCode(String code)`.
- `service.CodeGeneratorService` — new service generating random base62 codes, checking uniqueness via the repository, bounded by `code-generation-max-attempts`.
- `service.ShortLinkService` — new service owning `createShortLink` and `resolve` behavior, transaction boundaries, and building the full short URL from `app.shortener.base-url`.
- `controller.ShortLinkController` — new controller for `POST /api/v1/links`.
- `controller.RedirectController` — new controller for `GET /{code}`.
- `dto.CreateShortLinkRequest` — new validated request record (`longUrl`).
- `dto.ShortLinkResponse` — new response record (`code`, `shortUrl`, `longUrl`, `createdAt`).
- `exception.ShortLinkNotFoundException` — new domain exception.
- `exception.CodeGenerationException` — new domain exception.
- `exception.GlobalExceptionHandler` — new `@RestControllerAdvice` mapping domain exceptions and validation failures to `ProblemDetail`.
- `config.ShortenerProperties` — new `@ConfigurationProperties(prefix = "app.shortener")` record binding `base-url`, `code-length`, `code-generation-max-attempts`.

## Design

### Entity — `model.ShortLink`
```java
@Entity
@Table(name = "short_link", indexes = @Index(name = "idx_short_link_code", columnList = "code", unique = true))
public class ShortLink {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 32)
    private String code;

    @Lob
    @Column(nullable = false)
    private String longUrl;

    @Column(nullable = false)
    private Instant createdAt;

    protected ShortLink() {}

    public ShortLink(String code, String longUrl, Instant createdAt) { ... }
    // getters only — entity is otherwise immutable
}
```
`@Column(unique = true)` plus the explicit `@Index` gives the DB-level guard against collision races; the unique constraint is the actual safety net, the repository pre-check is an optimization to reduce failed inserts.

### Repository — `repository.ShortLinkRepository`
```java
public interface ShortLinkRepository extends JpaRepository<ShortLink, Long> {
    Optional<ShortLink> findByCode(String code);
    boolean existsByCode(String code);
}
```

### Configuration — `config.ShortenerProperties`
```java
@ConfigurationProperties(prefix = "app.shortener")
public record ShortenerProperties(
    String baseUrl,
    int codeLength,
    int codeGenerationMaxAttempts
) {
    public ShortenerProperties {
        if (baseUrl == null || baseUrl.isBlank())
            throw new IllegalStateException("app.shortener.base-url must be set");
        if (codeLength <= 0)
            throw new IllegalStateException("app.shortener.code-length must be positive");
        if (codeGenerationMaxAttempts <= 0)
            throw new IllegalStateException("app.shortener.code-generation-max-attempts must be positive");
    }
}
```
Registered via `@EnableConfigurationProperties(ShortenerProperties.class)` on the application class (or a `@Configuration` class in `config`). Compact-constructor validation fails fast at startup per the standards — a missing/blank property throws during context refresh, not on first request.

### Code generation — `service.CodeGeneratorService`
```java
@Service
public class CodeGeneratorService {
    private final ShortLinkRepository repository;
    private final ShortenerProperties properties;
    private final SecureRandom random = new SecureRandom();
    private static final String ALPHABET = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";

    public CodeGeneratorService(ShortLinkRepository repository, ShortenerProperties properties) { ... }

    public String generateUniqueCode() {
        for (int attempt = 0; attempt < properties.codeGenerationMaxAttempts(); attempt++) {
            String candidate = randomCode(properties.codeLength());
            if (!repository.existsByCode(candidate)) {
                return candidate;
            }
        }
        throw new CodeGenerationException(
            "Unable to generate a unique code after " + properties.codeGenerationMaxAttempts() + " attempts");
    }

    private String randomCode(int length) { ... }
}
```
This is a read-only existence check outside any write transaction — no `@Transactional` needed here; the actual persistence transaction is owned by `ShortLinkService`.

### Service — `service.ShortLinkService`
```java
@Service
public class ShortLinkService {
    private final ShortLinkRepository repository;
    private final CodeGeneratorService codeGenerator;
    private final ShortenerProperties properties;

    public ShortLinkService(ShortLinkRepository repository, CodeGeneratorService codeGenerator, ShortenerProperties properties) { ... }

    @Transactional
    public ShortLinkResponse createShortLink(CreateShortLinkRequest request) {
        String code = codeGenerator.generateUniqueCode();
        ShortLink saved = repository.save(new ShortLink(code, request.longUrl(), Instant.now()));
        return toResponse(saved);
    }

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
`generateUniqueCode()` is called inside the `@Transactional` method; this keeps the transaction mostly cheap (one `existsByCode` query per attempt, bounded by `codeGenerationMaxAttempts`, in-memory H2) while still committing the insert atomically with the chosen code. No remote calls are involved.

### DTOs
```java
public record CreateShortLinkRequest(
    @NotBlank
    @Pattern(regexp = "^https?://[^\\s]+$", message = "longUrl must be a valid http(s) URL")
    String longUrl
) {}

public record ShortLinkResponse(
    String code,
    String shortUrl,
    String longUrl,
    Instant createdAt
) {}
```

### Controllers
```java
@RestController
@RequestMapping("/api/v1/links")
public class ShortLinkController {
    private final ShortLinkService service;

    public ShortLinkController(ShortLinkService service) { ... }

    @PostMapping
    public ResponseEntity<ShortLinkResponse> create(@Valid @RequestBody CreateShortLinkRequest request) {
        ShortLinkResponse response = service.createShortLink(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }
}

@Controller
public class RedirectController {
    private final ShortLinkService service;

    public RedirectController(ShortLinkService service) { ... }

    @GetMapping("/{code}")
    public ResponseEntity<Void> redirect(@PathVariable String code) {
        String longUrl = service.resolve(code);
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(longUrl)).build();
    }
}
```
`RedirectController` is a plain `@Controller` (not `@RestController`) since it returns no body, only headers/status — HTTP-only concern, no business logic.

### Exceptions & Global Handler
```java
public class ShortLinkNotFoundException extends RuntimeException {
    public ShortLinkNotFoundException(String code) {
        super("No short link found for code: " + code);
    }
}

public class CodeGenerationException extends RuntimeException {
    public CodeGenerationException(String message) { super(message); }
}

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
            .map(fe -> fe.getField() + ": " + fe.getDefaultMessage())
            .collect(Collectors.joining("; "));
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, detail);
    }
}
```

### Data model / schema change
New table `short_link` (id, code, long_url, created_at) — purely additive since nothing exists yet. `ddl-auto: update` creates it on first run.

## Risks & Trade-offs

- **Random code collisions under load**: relying on `existsByCode` check then `save` is not atomic — two concurrent requests could both pass the existence check for the same code before either commits, then one insert fails on the DB unique constraint with a raw `DataIntegrityViolationException` rather than a clean retry. Given code length 7 (base62 ⇒ 62^7 ≈ 3.5×10^12 possibilities) and expected low concurrency in this in-memory H2 setup, the probability is negligible for this capability; if it becomes a real concern, we'd need to catch the constraint-violation and retry inside `createShortLink`, which is deferred since it adds complexity not asked for here.
- **Pattern-based URL validation is shallow**: `@Pattern` accepts some malformed URLs (e.g. bad encoding) and rejects some valid edge cases (e.g. URLs with unusual but legal characters). A stricter validator (e.g. `java.net.URI` parsing in the service) would be more correct but adds business-rule-like logic beyond bean validation; chosen trade-off favors simplicity and the "validate in DTO" standard.
- **`CodeGenerationException` mapped to 503 ties transient exhaustion to a whole-service-unavailable signal**, even though only code generation is affected — acceptable since this capability has no other failure mode, but could be confusing if the service later has unrelated causes for 503.
- **Full-attempt existence checks inside the write transaction** (one query per attempt, up to `code-generation-max-attempts`) keeps the insert atomic with code selection but lengthens the transaction slightly versus generating the code entirely outside the transaction; chosen for correctness (avoids a TOCTOU window between generation and persistence in normal no-collision cases) at a small cost to transaction tightness.

## Open Questions

NONE

## Approval Note

This design is ready for human sign-off before implementation.