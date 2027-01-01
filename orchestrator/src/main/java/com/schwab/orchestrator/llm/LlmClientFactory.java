package com.schwab.orchestrator.llm;

import com.schwab.orchestrator.prompt.PromptLibrary;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Selects the LLM backing for every agent at startup: live Claude (with template fallback)
 * when an API key is configured, otherwise the deterministic template client so the pipeline
 * runs end-to-end offline.
 */
@Configuration
public class LlmClientFactory {

    private static final Logger log = LoggerFactory.getLogger(LlmClientFactory.class);

    /**
     * Resolved in code rather than as a property default. A placeholder {@code api-key: ""} in
     * application.yml makes the property present-but-empty, which means a
     * {@code ${orchestrator.llm.api-key:${ANTHROPIC_API_KEY:}}} default never evaluates - the
     * environment variable is silently ignored and the run quietly uses templated output.
     */
    private static String resolveApiKey(String configured) {
        if (configured != null && !configured.isBlank()) {
            return configured;
        }
        String fromEnvironment = System.getenv("ANTHROPIC_API_KEY");
        return fromEnvironment == null ? "" : fromEnvironment.trim();
    }

    @Bean
    public LlmClient llmClient(@Value("${orchestrator.llm.api-key:}") String configuredApiKey,
                                @Value("${orchestrator.llm.model:claude-sonnet-5}") String model,
                                @Value("${orchestrator.llm.max-tokens:16384}") int maxTokens,
                                @Value("${orchestrator.llm.api-url:https://api.anthropic.com/v1/messages}")
                                String apiUrl,
                                PromptLibrary prompts) {
        String apiKey = resolveApiKey(configuredApiKey);
        if (apiKey.isBlank()) {
            log.info("No Anthropic API key configured (checked orchestrator.llm.api-key and the "
                    + "ANTHROPIC_API_KEY environment variable) - agents will use the deterministic "
                    + "template client");
            return new TemplateLlmClient(prompts);
        }
        log.info("Agents will call {} (max_tokens={}), degrading to templated output only on a "
                + "transient failure", model, maxTokens);
        return new FallbackLlmClient(new ClaudeLlmClient(apiKey, model, maxTokens, apiUrl),
                new TemplateLlmClient(prompts));
    }
}
