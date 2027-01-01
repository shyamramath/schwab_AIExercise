## Test Plan

Testing follows the levels implied by the layering:

- **Unit tests** (Mockito, no Spring context) for each service and for the config record's
  fail-fast validation:
  - `ShortenerProperties` — compact-constructor validation for each guarded field.
  - `CodeGeneratorService` — uniqueness retry logic and the bounded-attempts failure path,
    repository mocked.
  - `ShortLinkService` — `createShortLink` and `resolve`, repository and code generator mocked,
    asserting the transaction-boundary methods' actual behaviour (short URL assembly, not-found
    exception).
  - `GlobalExceptionHandler` — each `@ExceptionHandler` method invoked directly to assert the
    `ProblemDetail` status and message, without needing MockMvc.
- **Repository test** (`@DataJpaTest`) for `ShortLinkRepository`'s derived queries
  (`findByCode`, `existsByCode`) against real H2, confirming the entity mapping persists and is
  queryable.
- **Integration tests** (`@SpringBootTest` + `MockMvc`) crossing the HTTP boundary:
  - `ShortLinkController` — successful creation (201, body shape, `shortUrl` built from
    `app.shortener.base-url`), and validation failures (blank / wrong-scheme `longUrl`) mapped to
    400 `ProblemDetail`.
  - `RedirectController` — successful redirect (302 + `Location` header) and unknown-code 404
    `ProblemDetail`, seeding state directly via the repository to keep the test focused on the
    controller/service/exception-handler path.

Each test class is package-private; each test method states the behaviour and expected outcome.

## Changed Files

### FILE: urlshortener/src/test/java/com/schwab/urlshortener/config/ShortenerPropertiesTest.java
```java
package com.schwab.urlshortener.config;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ShortenerPropertiesTest {

    @Test
    void constructor_acceptsValidValues() {
        ShortenerProperties properties = new ShortenerProperties("http://localhost:8080", 7, 5);

        assertThat(properties.baseUrl()).isEqualTo("http://localhost:8080");
        assertThat(properties.codeLength()).isEqualTo(7);
        assertThat(properties.codeGenerationMaxAttempts()).isEqualTo(5);
    }

    @Test
    void constructor_rejectsBlankBaseUrl() {
        assertThatThrownBy(() -> new ShortenerProperties("   ", 7, 5))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("base-url");
    }

    @Test
    void constructor_rejectsNullBaseUrl() {
        assertThatThrownBy(() -> new ShortenerProperties(null, 7, 5))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("base-url");
    }

    @Test
    void constructor_rejectsNonPositiveCodeLength() {
        assertThatThrownBy(() -> new ShortenerProperties("http://localhost:8080", 0, 5))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("code-length");
    }

    @Test
    void constructor_rejectsNonPositiveMaxAttempts() {
        assertThatThrownBy(() -> new ShortenerProperties("http://localhost:8080", 7, 0))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("code-generation-max-attempts");
    }
}
```

### FILE: urlshortener/src/test/java/com/schwab/urlshortener/service/CodeGeneratorServiceTest.java
```java
package com.schwab.urlshortener.service;

import com.schwab.urlshortener.config.ShortenerProperties;
import com.schwab.urlshortener.exception.CodeGenerationException;
import com.schwab.urlshortener.repository.ShortLinkRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CodeGeneratorServiceTest {

    @Mock
    private ShortLinkRepository repository;

    @Test
    void generateUniqueCode_returnsCandidateOfConfiguredLength_whenFirstAttemptIsUnique() {
        ShortenerProperties properties = new ShortenerProperties("http://localhost:8080", 7, 5);
        CodeGeneratorService service = new CodeGeneratorService(repository, properties);
        when(repository.existsByCode(anyString())).thenReturn(false);

        String code = service.generateUniqueCode();

        assertThat(code).hasSize(7);
        assertThat(code).matches("^[0-9a-zA-Z]+$");
    }

    @Test
    void generateUniqueCode_respectsConfiguredCodeLength() {
        ShortenerProperties properties = new ShortenerProperties("http://localhost:8080", 12, 5);
        CodeGeneratorService service = new CodeGeneratorService(repository, properties);
        when(repository.existsByCode(anyString())).thenReturn(false);

        String code = service.generateUniqueCode();

        assertThat(code).hasSize(12);
    }

    @Test
    void generateUniqueCode_retriesUntilAnUnusedCandidateIsFound() {
        ShortenerProperties properties = new ShortenerProperties("http://localhost:8080", 7, 5);
        CodeGeneratorService service = new CodeGeneratorService(repository, properties);
        when(repository.existsByCode(anyString())).thenReturn(true, true, false);

        String code = service.generateUniqueCode();

        assertThat(code).isNotBlank();
        verify(repository, times(3)).existsByCode(anyString());
    }

    @Test
    void generateUniqueCode_throwsCodeGenerationException_afterExhaustingAllAttempts() {
        ShortenerProperties properties = new ShortenerProperties("http://localhost:8080", 7, 3);
        CodeGeneratorService service = new CodeGeneratorService(repository, properties);
        when(repository.existsByCode(anyString())).thenReturn(true);

        assertThatThrownBy(service::generateUniqueCode)
            .isInstanceOf(CodeGenerationException.class)
            .hasMessageContaining("3 attempts");
        verify(repository, times(3)).existsByCode(anyString());
    }
}
```

### FILE: urlshortener/src/test/java/com/schwab/urlshortener/service/ShortLinkServiceTest.java
```java
package com.schwab.urlshortener.service;

import com.schwab.urlshortener.config.ShortenerProperties;
import com.schwab.urlshortener.dto.CreateShortLinkRequest;
import com.schwab.urlshortener.dto.ShortLinkResponse;
import com.schwab.urlshortener.exception.ShortLinkNotFoundException;
import com.schwab.urlshortener.model.ShortLink;
import com.schwab.urlshortener.repository.ShortLinkRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ShortLinkServiceTest {

    @Mock
    private ShortLinkRepository repository;

    @Mock
    private CodeGeneratorService codeGenerator;

    private final ShortenerProperties properties = new ShortenerProperties("http://short.ly", 7, 5);

    @Test
    void createShortLink_persistsGeneratedCodeAndReturnsShortUrlBuiltFromBaseUrl() {
        ShortLinkService service = new ShortLinkService(repository, codeGenerator, properties);
        when(codeGenerator.generateUniqueCode()).thenReturn("abc1234");
        when(repository.save(any(ShortLink.class))).thenAnswer(invocation -> invocation.getArgument(0));
        CreateShortLinkRequest request = new CreateShortLinkRequest("https://example.com/page");

        ShortLinkResponse response = service.createShortLink(request);

        assertThat(response.code()).isEqualTo("abc1234");
        assertThat(response.shortUrl()).isEqualTo("http://short.ly/abc1234");
        assertThat(response.longUrl()).isEqualTo("https://example.com/page");
        assertThat(response.createdAt()).isNotNull();
        verify(repository).save(any(ShortLink.class));
    }

    @Test
    void resolve_returnsLongUrl_whenCodeExists() {
        ShortLinkService service = new ShortLinkService(repository, codeGenerator, properties);
        ShortLink link = new ShortLink("abc1234", "https://example.com/target", Instant.now());
        when(repository.findByCode("abc1234")).thenReturn(Optional.of(link));

        String longUrl = service.resolve("abc1234");

        assertThat(longUrl).isEqualTo("https://example.com/target");
    }

    @Test
    void resolve_throwsShortLinkNotFoundException_whenCodeIsUnknown() {
        ShortLinkService service = new ShortLinkService(repository, codeGenerator, properties);
        when(repository.findByCode("missing")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.resolve("missing"))
            .isInstanceOf(ShortLinkNotFoundException.class)
            .hasMessageContaining("missing");
    }
}
```

### FILE: urlshortener/src/test/java/com/schwab/urlshortener/exception/GlobalExceptionHandlerTest.java
```java
package com.schwab.urlshortener.exception;

import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;

import static org.assertj.core.api.Assertions.assertThat;

class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void handleNotFound_mapsToNotFoundStatusWithExceptionMessage() {
        ProblemDetail detail = handler.handleNotFound(new ShortLinkNotFoundException("abc123"));

        assertThat(detail.getStatus()).isEqualTo(HttpStatus.NOT_FOUND.value());
        assertThat(detail.getDetail()).isEqualTo("No short link found for code: abc123");
    }

    @Test
    void handleGenerationExhausted_mapsToServiceUnavailableStatusWithExceptionMessage() {
        ProblemDetail detail = handler.handleGenerationExhausted(new CodeGenerationException("no codes left"));

        assertThat(detail.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE.value());
        assertThat(detail.getDetail()).isEqualTo("no codes left");
    }

    @Test
    void handleValidation_mapsFieldErrorsToBadRequestDetail() throws NoSuchMethodException {
        MethodParameter parameter = new MethodParameter(
            DummyTarget.class.getDeclaredMethod("dummy", String.class), 0);
        BeanPropertyBindingResult bindingResult =
            new BeanPropertyBindingResult(new Object(), "createShortLinkRequest");
        bindingResult.addError(new FieldError(
            "createShortLinkRequest", "longUrl", "longUrl must not be blank"));
        MethodArgumentNotValidException ex = new MethodArgumentNotValidException(parameter, bindingResult);

        ProblemDetail detail = handler.handleValidation(ex);

        assertThat(detail.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
        assertThat(detail.getDetail()).isEqualTo("longUrl: longUrl must not be blank");
    }

    private static class DummyTarget {
        void dummy(String arg) {
        }
    }
}
```

### FILE: urlshortener/src/test/java/com/schwab/urlshortener/repository/ShortLinkRepositoryTest.java
```java
package com.schwab.urlshortener.repository;

import com.schwab.urlshortener.model.ShortLink;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
class ShortLinkRepositoryTest {

    @Autowired
    private ShortLinkRepository repository;

    @Autowired
    private TestEntityManager entityManager;

    @Test
    void findByCode_returnsStoredLink_whenCodeExists() {
        entityManager.persistAndFlush(new ShortLink("abc1234", "https://example.com", Instant.now()));

        Optional<ShortLink> found = repository.findByCode("abc1234");

        assertThat(found).isPresent();
        assertThat(found.get().getLongUrl()).isEqualTo("https://example.com");
    }

    @Test
    void findByCode_returnsEmpty_whenCodeDoesNotExist() {
        Optional<ShortLink> found = repository.findByCode("missing");

        assertThat(found).isEmpty();
    }

    @Test
    void existsByCode_returnsTrue_whenCodeIsTaken() {
        entityManager.persistAndFlush(new ShortLink("taken12", "https://example.com", Instant.now()));

        assertThat(repository.existsByCode("taken12")).isTrue();
    }

    @Test
    void existsByCode_returnsFalse_whenCodeIsAvailable() {
        assertThat(repository.existsByCode("free123")).isFalse();
    }
}
```

### FILE: urlshortener/src/test/java/com/schwab/urlshortener/controller/ShortLinkControllerIntegrationTest.java
```java
package com.schwab.urlshortener.controller;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Transactional
class ShortLinkControllerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void create_returnsCreatedWithGeneratedCodeAndShortUrl() throws Exception {
        mockMvc.perform(post("/api/v1/links")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"longUrl\":\"https://example.com/some/page\"}"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.code").isNotEmpty())
            .andExpect(jsonPath("$.shortUrl").value(Matchers.startsWith("http://localhost:8080/")))
            .andExpect(jsonPath("$.longUrl").value("https://example.com/some/page"))
            .andExpect(jsonPath("$.createdAt").isNotEmpty());
    }

    @Test
    void create_rejectsBlankLongUrl_withBadRequestProblemDetail() throws Exception {
        mockMvc.perform(post("/api/v1/links")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"longUrl\":\"\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.detail").value(Matchers.containsString("longUrl")));
    }

    @Test
    void create_rejectsUrlWithoutHttpScheme_withBadRequestProblemDetail() throws Exception {
        mockMvc.perform(post("/api/v1/links")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"longUrl\":\"ftp://example.com/file\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.detail").value(Matchers.containsString("longUrl")));
    }
}
```

### FILE: urlshortener/src/test/java/com/schwab/urlshortener/controller/RedirectControllerIntegrationTest.java
```java
package com.schwab.urlshortener.controller;

import com.schwab.urlshortener.model.ShortLink;
import com.schwab.urlshortener.repository.ShortLinkRepository;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Transactional
class RedirectControllerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ShortLinkRepository repository;

    @Test
    void redirect_returnsFoundWithLocationHeader_whenCodeExists() throws Exception {
        repository.save(new ShortLink("exist01", "https://example.com/target", Instant.now()));

        mockMvc.perform(get("/exist01"))
            .andExpect(status().isFound())
            .andExpect(header().string("Location", "https://example.com/target"));
    }

    @Test
    void redirect_returnsNotFoundProblemDetail_whenCodeIsUnknown() throws Exception {
        mockMvc.perform(get("/unknown-code"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.detail").value(Matchers.containsString("unknown-code")));
    }
}
```

## Coverage Notes

- **Happy path**: code generation succeeding on first try, `createShortLink` persisting and
  returning a correctly-built `shortUrl`, `resolve` returning the stored URL, the full HTTP
  create flow (201 + body), and the full HTTP redirect flow (302 + `Location`).
- **Failure paths**: `CodeGeneratorService` exhausting all attempts (`CodeGenerationException`,
  verified attempt count), `ShortLinkService.resolve` on an unknown code
  (`ShortLinkNotFoundException`), bean-validation failures on `longUrl` (blank and
  wrong-scheme) surfaced as 400 `ProblemDetail`, and a 404 `ProblemDetail` on redirect of an
  unknown code.
- **Boundaries/edge cases**: `ShortenerProperties` validation for null/blank base URL and
  non-positive `codeLength`/`codeGenerationMaxAttempts`; generated-code length matches
  configuration for two different lengths; repository derived queries for both "found" and
  "not found"/"not taken" cases.
- **Regression risk remaining**: the concurrent-collision race acknowledged in the design (two
  requests passing the `existsByCode` check for the same code before either commits) is not
  exercised — it would require forcing non-deterministic thread interleaving against H2 and the
  design explicitly defers handling it, so no test asserts behaviour under that race. The
  exact wording of the validation `@Pattern` regex beyond the two cases tested (blank, wrong
  scheme) is not exhaustively fuzzed; this is an accepted shallow-validation trade-off per the
  design's own risk note.

## Open Questions

NONE