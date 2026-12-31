package com.schwab.orchestrator.clarification;

/** A question parsed out of an agent's output, before it is persisted against a run. */
public record ClarificationQuestion(String question, String whyItMatters) {
}
