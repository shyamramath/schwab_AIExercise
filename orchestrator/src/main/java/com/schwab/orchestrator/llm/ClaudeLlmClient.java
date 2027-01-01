package com.schwab.orchestrator.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * Calls the Anthropic Messages API so agents can do live requirement analysis, design reasoning,
 * and code/test/doc generation.
 *
 * <p>Failures are classified rather than lumped together: a rate limit or a server error is
 * transient and may be worked around, while an authentication failure or an unknown model name can
 * never succeed as configured and must surface instead of being quietly absorbed.
 */
public class ClaudeLlmClient implements LlmClient {

    private static final Logger log = LoggerFactory.getLogger(ClaudeLlmClient.class);
    private static final String ANTHROPIC_VERSION = "2023-06-01";

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final String apiKey;
    private final String model;
    private final int maxTokens;
    private final String apiUrl;

    public ClaudeLlmClient(String apiKey, String model, int maxTokens, String apiUrl) {
        this.apiKey = apiKey;
        this.model = model;
        this.maxTokens = maxTokens;
        this.apiUrl = apiUrl;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    @Override
    public String complete(String systemPrompt, String userPrompt) {
        try {
            ObjectNode body = objectMapper.createObjectNode();
            body.put("model", model);
            body.put("max_tokens", maxTokens);
            body.put("system", systemPrompt);
            ArrayNode messages = body.putArray("messages");
            ObjectNode userMessage = messages.addObject();
            userMessage.put("role", "user");
            userMessage.put("content", userPrompt);

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(apiUrl))
                    // Generous: a stage emitting several complete files is a long generation.
                    .timeout(Duration.ofMinutes(10))
                    .header("x-api-key", apiKey)
                    .header("anthropic-version", ANTHROPIC_VERSION)
                    .header("content-type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new LlmCallException(
                        "Claude API returned HTTP " + response.statusCode() + ": " + response.body(),
                        isTransient(response.statusCode()));
            }

            JsonNode root = objectMapper.readTree(response.body());
            StringBuilder text = new StringBuilder();
            for (JsonNode block : root.path("content")) {
                if ("text".equals(block.path("type").asText())) {
                    text.append(block.path("text").asText());
                }
            }
            if (text.isEmpty()) {
                throw new LlmCallException("Claude API response contained no text content");
            }

            // A response cut off at the token ceiling is unusable for a stage that must emit whole
            // files: the last one is truncated mid-content. Say so rather than letting the exit gate
            // report the symptom as "produced no files".
            String stopReason = root.path("stop_reason").asText();
            if ("max_tokens".equals(stopReason)) {
                log.warn("Model output hit the {}-token ceiling and was truncated; "
                        + "raise orchestrator.llm.max-tokens or reduce the scope of this run", maxTokens);
            }
            return text.toString();
        } catch (LlmCallException e) {
            throw e;
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            // Network-level: worth a retry or a fallback.
            log.warn("Claude API call failed: {}", e.getMessage());
            throw new LlmCallException("Claude API call failed: " + e.getMessage(), e, true);
        } catch (RuntimeException e) {
            throw new LlmCallException("Claude API call failed: " + e.getMessage(), e, true);
        }
    }

    /**
     * 429 and 5xx are weather. Every other 4xx - a bad key, a retired model, a malformed request -
     * is a configuration error that will fail identically on every attempt.
     */
    private static boolean isTransient(int statusCode) {
        return statusCode == 429 || statusCode == 408 || statusCode >= 500;
    }

    @Override
    public String mode() {
        return "claude-live(" + model + ")";
    }
}
