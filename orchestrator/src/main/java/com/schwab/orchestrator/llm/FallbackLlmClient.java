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
            // Only weather gets worked around. A misconfiguration must not be absorbed: degrading
            // past a bad key or a retired model yields a run that passes every gate and returns a
            // GO verdict with nothing in it written by a model, and the only trace is a line in an
            // audit payload. Failing loudly is the whole point.
            if (!e.isTransient()) {
                log.error("Model call failed permanently; not falling back: {}", e.getMessage());
                throw e;
            }
            log.warn("Falling back to {} after a transient model failure: {}", fallback.mode(),
                    e.getMessage());
            lastMode = fallback.mode() + " (fallback after: " + e.getMessage() + ")";
            return fallback.complete(systemPrompt, userPrompt);
        }
    }

    @Override
    public String mode() {
        return lastMode;
    }
}
