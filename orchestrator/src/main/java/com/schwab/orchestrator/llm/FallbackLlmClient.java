package com.schwab.orchestrator.llm;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Wraps the live Claude client with the deterministic template client. A failed API call
 * degrades that single stage to templated output instead of aborting the run; {@link #mode()}
 * reports which path actually produced the last response so the audit trail records it.
 */
public class FallbackLlmClient implements LlmClient {

    private static final Logger log = LoggerFactory.getLogger(FallbackLlmClient.class);

    private final LlmClient primary;
    private final LlmClient fallback;

    private volatile String lastMode;

    public FallbackLlmClient(LlmClient primary, LlmClient fallback) {
        this.primary = primary;
        this.fallback = fallback;
        this.lastMode = primary.mode();
    }

    @Override
    public String complete(String systemPrompt, String userPrompt) {
        try {
            String response = primary.complete(systemPrompt, userPrompt);
            lastMode = primary.mode();
            return response;
        } catch (LlmCallException e) {
            log.warn("Falling back to {} after primary LLM failure: {}", fallback.mode(), e.getMessage());
            lastMode = fallback.mode() + " (fallback after: " + e.getMessage() + ")";
            return fallback.complete(systemPrompt, userPrompt);
        }
    }

    @Override
    public String mode() {
        return lastMode;
    }
}
