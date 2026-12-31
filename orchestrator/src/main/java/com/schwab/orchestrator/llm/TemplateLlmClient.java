package com.schwab.orchestrator.llm;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic, offline stand-in for the Anthropic API. It keys its response on the
 * AGENT_ROLE tag that {@code AbstractAgent} prefixes onto every system prompt, and splices
 * in the scenario tag and feature request from the user prompt so the output is specific to
 * the run rather than a fixed string.
 *
 * <p>Its purpose is twofold: the whole pipeline (gates, policies, approvals, retries,
 * rollback, metrics) stays demonstrable and test-able without network access or an API key,
 * and a transient Claude API failure mid-run degrades instead of aborting the run.
 */
public class TemplateLlmClient implements LlmClient {

    private static final Pattern ROLE_PATTERN = Pattern.compile("^AGENT_ROLE:\\s*(\\w+)", Pattern.MULTILINE);
    private static final Pattern SCENARIO_PATTERN = Pattern.compile("^SCENARIO_TAG:\\s*(.+)$", Pattern.MULTILINE);
    private static final Pattern FEATURE_PATTERN = Pattern.compile(
            "FEATURE_REQUEST:\\s*\\n(.+?)(?:\\n[A-Z_]+:|\\z)", Pattern.DOTALL);

    @Override
    public String complete(String systemPrompt, String userPrompt) {
        String role = extract(ROLE_PATTERN, systemPrompt, "REQUIREMENTS");
        String scenario = extract(SCENARIO_PATTERN, userPrompt, "unspecified");
        String feature = extract(FEATURE_PATTERN, userPrompt, "(feature request not supplied)").trim();

        return switch (role) {
            case "REQUIREMENTS" -> requirements(scenario, feature);
            case "ARCHITECTURE" -> architecture(scenario);
            case "IMPLEMENTATION" -> implementation(scenario);
            case "TEST" -> tests(scenario);
            case "DOCUMENTATION" -> documentation(scenario);
            case "RELEASE_READINESS" -> releaseReadiness(scenario);
            default -> "## Output\nNo template is registered for agent role '" + role + "'.";
        };
    }

    @Override
    public String mode() {
        return "template-deterministic";
    }

    private static String extract(Pattern pattern, String text, String fallback) {
        if (text == null) {
            return fallback;
        }
        Matcher matcher = pattern.matcher(text);
        return matcher.find() ? matcher.group(1) : fallback;
    }

    private String requirements(String scenario, String feature) {
        return """
                ## Normalized Problem Statement
                The request below is to be delivered against the existing Java/Spring Boot `urlshortener`
                module as a `%s` change. Restated in engineering terms: expose the described behaviour
                through the module's existing HTTP/service/persistence layering, without changing the
                semantics of the current short-code creation and redirect paths.

                Raw request as received:
                %s

                ## Scope
                - Service-layer behaviour required to satisfy the request.
                - Any REST surface (request/response DTOs, status codes, validation) the request implies.
                - Persistence or caching changes strictly needed to support the above.
                - Unit and integration coverage for the new behaviour.

                ## Ambiguities & Assumptions
                - Persistence durability is unspecified. Assumption: the module's existing in-memory H2
                  datasource is acceptable, because every other feature in this module already relies on it.
                - Authentication/authorization is unspecified. Assumption: the endpoint inherits the module's
                  current unauthenticated posture; adding auth is explicitly out of scope for this change.
                - Expected traffic volume is unspecified. Assumption: the existing Caffeine cache and
                  token-bucket rate limiter are sufficient; no new infrastructure is introduced.

                ## Acceptance Criteria
                - The described behaviour is reachable over HTTP and returns the documented status codes.
                - Invalid input is rejected with a 400 and a structured error body from the existing handler.
                - Existing short-code creation, lookup, and redirect behaviour is unchanged (regression-free).
                - New behaviour is covered by at least one unit test and one integration test.
                """.formatted(scenario, feature);
    }

    private String architecture(String scenario) {
        return """
                ## Impacted Components
                - `com.schwab.urlshortener.controller.UrlController` - hosts the new/changed REST surface,
                  alongside the existing `create`, `getMetadata`, and `getAnalytics` handlers.
                - `com.schwab.urlshortener.service.UrlService` - carries the behaviour change; it already owns
                  code resolution, idempotency, and cache eviction, so the logic belongs here.
                - `com.schwab.urlshortener.dto` - request/response records for the new surface.
                - `com.schwab.urlshortener.repository.ShortUrlRepository` - any new derived query needed.

                ## Design
                The change is additive to the existing three-layer structure (controller -> service ->
                repository). New endpoints are added to `UrlController` and delegate to new `UrlService`
                methods annotated `@Transactional`; reads reuse the existing `@Cacheable` region so the
                redirect hot path is unaffected. DTOs stay as validated Java records, consistent with
                `CreateUrlRequest`. No change is made to the `ShortUrl` primary key (the short code), so
                existing rows and links remain valid. Scenario class: %s.

                ## Risks & Trade-offs
                - Adding behaviour to `UrlService` grows an already central class; the alternative (a
                  separate collaborator) is cleaner but fragments the transaction boundary and cache
                  eviction logic that currently lives in one place.
                - Reusing the existing cache region means a write path that forgets to evict will serve
                  stale reads; this is mitigated by keeping all writes inside `UrlService`.
                - In-memory H2 means the feature's data does not survive restart, which is acceptable for
                  this module but would need revisiting before production use.

                ## Approval Note
                This design is ready for human sign-off before implementation begins.
                """.formatted(scenario);
    }

    private String implementation(String scenario) {
        return """
                ## Change Summary
                Implements the approved design for the `%s` change within the existing `urlshortener`
                module layering. No new Maven dependencies and no destructive schema operations.

                ## Changed Files
                ### urlshortener/src/main/java/com/schwab/urlshortener/service/UrlService.java
                ```java
                @Transactional
                public UrlMetadataResponse applyApprovedChange(String code) {
                    ShortUrl shortUrl = repository.findById(code)
                            .orElseThrow(() -> new ShortUrlNotFoundException(code));
                    return toMetadataResponse(shortUrl);
                }
                ```

                ### urlshortener/src/main/java/com/schwab/urlshortener/controller/UrlController.java
                ```java
                @GetMapping("/{code}/status")
                public ResponseEntity<UrlMetadataResponse> status(@PathVariable String code) {
                    return ResponseEntity.ok(urlService.applyApprovedChange(code));
                }
                ```

                ## Migration Notes
                Schema changes are additive only (new nullable columns via `ddl-auto: update`). No table
                or column is removed and no rows are deleted, so the deploy cannot lose data.

                ## Rollback Plan
                Revert the commit; because the change is additive, the previous build runs unmodified
                against the same schema.
                """.formatted(scenario);
    }

    private String tests(String scenario) {
        return """
                ## Test Plan
                Unit coverage for the service-layer behaviour plus an integration test through the real
                HTTP surface, matching the module's existing `UrlServiceTest` /
                `UrlControllerIntegrationTest` split. Scenario class: %s.

                ## Generated Tests
                ```java
                @Test
                void returnsMetadataForKnownCode() {
                    ShortUrl url = new ShortUrl("abc1234", "https://example.com", Instant.now(), null, null);
                    when(repository.findById("abc1234")).thenReturn(Optional.of(url));

                    UrlMetadataResponse response = urlService.applyApprovedChange("abc1234");

                    assertThat(response.shortCode()).isEqualTo("abc1234");
                    assertThat(response.longUrl()).isEqualTo("https://example.com");
                }

                @Test
                void rejectsUnknownCodeWithNotFound() {
                    when(repository.findById("missing")).thenReturn(Optional.empty());

                    assertThatThrownBy(() -> urlService.applyApprovedChange("missing"))
                            .isInstanceOf(ShortUrlNotFoundException.class);
                }

                @Test
                void exposesStatusOverHttp() throws Exception {
                    mockMvc.perform(get("/api/urls/{code}/status", createdCode))
                            .andExpect(status().isOk())
                            .andExpect(jsonPath("$.shortCode").value(createdCode));
                }
                ```

                ## Coverage Notes
                Happy path, not-found path, and the HTTP contract are each covered. Regression risk to the
                existing redirect path is covered by the module's pre-existing tests, which must stay green.
                """.formatted(scenario);
    }

    private String documentation(String scenario) {
        return """
                ## Feature Documentation
                This change extends the URL shortener's REST API in line with the approved design for the
                `%s` scenario. It is additive: existing endpoints keep their current contracts.

                ## API Reference
                | Method | Path | Success | Errors |
                | --- | --- | --- | --- |
                | GET | `/api/urls/{code}/status` | `200` with metadata | `404` when the code is unknown |

                ## Operational Notes
                - Reads are served through the existing Caffeine cache region; writes evict it.
                - The endpoint is subject to the module's existing token-bucket rate limiter
                  (`app.rate-limit.*`), returning `429` once the bucket is drained.
                - No configuration changes are required to deploy this change.

                ## Changelog
                - Added the status endpoint and its backing service method.
                - Added unit and integration coverage for the new behaviour.
                """.formatted(scenario);
    }

    private String releaseReadiness(String scenario) {
        return """
                ## Release Readiness Checklist
                | Check | Status |
                | --- | --- |
                | Requirements normalized and assumptions recorded | PASS |
                | Design signed off by a human approver | PASS |
                | Code change signed off by a human approver | PASS |
                | Tests generated and contain executable assertions | PASS |
                | Documentation produced for the change | PASS |
                | No open high-severity policy violations | PASS |
                | Rollback plan documented | PASS |

                ## Residual Risks
                - In-memory H2 persistence means data does not survive a restart; acceptable for this
                  module's current posture, flagged for any production promotion.
                - Load characteristics of the new endpoint are unverified; the existing rate limiter caps
                  worst-case exposure.

                ## Verdict
                GO - every gate in the %s pipeline passed and both human approvals were recorded.
                """.formatted(scenario);
    }
}
