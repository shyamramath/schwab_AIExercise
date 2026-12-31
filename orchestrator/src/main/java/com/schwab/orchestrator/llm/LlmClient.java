package com.schwab.orchestrator.llm;

public interface LlmClient {

    String complete(String systemPrompt, String userPrompt);

    /** A short label identifying which implementation produced a response, for audit lineage. */
    String mode();
}
