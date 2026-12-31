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

    @Bean
    public LlmClient llmClient(@Value("${orchestrator.llm.api-key:${ANTHROPIC_API_KEY:}}") String apiKey,
                                PromptLibrary prompts) {
        if (apiKey == null || apiKey.isBlank()) {
            log.info("No Anthropic API key configured - agents will use the deterministic template client");
            return new TemplateLlmClient(prompts);
        }
        log.info("Anthropic API key detected - agents will call Claude with template fallback on failure");
        return new FallbackLlmClient(new ClaudeLlmClient(apiKey), new TemplateLlmClient(prompts));
    }
}
