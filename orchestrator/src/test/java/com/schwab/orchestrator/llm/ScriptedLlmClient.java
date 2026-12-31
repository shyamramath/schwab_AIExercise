package com.schwab.orchestrator.llm;

import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Test double that lets a test script what a specific agent role returns for its next N calls,
 * delegating to the real template client for everything else. Used to drive gate failures,
 * retries, and policy violations deterministically.
 */
public class ScriptedLlmClient implements LlmClient {

    private final LlmClient delegate;

    public ScriptedLlmClient(LlmClient delegate) {
        this.delegate = delegate;
    }
    private final Map<String, Queue<String>> scripted = new ConcurrentHashMap<>();

    /** Queues {@code count} canned responses for the given agent role, consumed in order. */
    public void script(String role, String response, int count) {
        Queue<String> queue = scripted.computeIfAbsent(role, r -> new ConcurrentLinkedQueue<>());
        for (int i = 0; i < count; i++) {
            queue.add(response);
        }
    }

    public void reset() {
        scripted.clear();
    }

    @Override
    public String complete(String systemPrompt, String userPrompt) {
        for (Map.Entry<String, Queue<String>> entry : scripted.entrySet()) {
            if (systemPrompt != null && systemPrompt.startsWith("AGENT_ROLE: " + entry.getKey())) {
                String scriptedResponse = entry.getValue().poll();
                if (scriptedResponse != null) {
                    return scriptedResponse;
                }
            }
        }
        return delegate.complete(systemPrompt, userPrompt);
    }

    @Override
    public String mode() {
        return "scripted-test";
    }
}
