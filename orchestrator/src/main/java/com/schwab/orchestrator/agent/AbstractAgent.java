package com.schwab.orchestrator.agent;

import com.schwab.orchestrator.llm.LlmClient;

public abstract class AbstractAgent implements Agent {

    protected final LlmClient llmClient;

    protected AbstractAgent(LlmClient llmClient) {
        this.llmClient = llmClient;
    }

    /**
     * The systemPrompt is tagged with AGENT_ROLE so a deterministic fallback client can
     * key its templated response on which agent is calling, without the agents needing
     * any knowledge of whether they're talking to a live model or the fallback.
     */
    protected AgentOutput callLlm(String role, String systemPromptBody, String userPrompt) {
        String systemPrompt = "AGENT_ROLE: " + role + "\n" + systemPromptBody;
        String content = llmClient.complete(systemPrompt, userPrompt);
        return new AgentOutput(content, llmClient.mode());
    }
}
