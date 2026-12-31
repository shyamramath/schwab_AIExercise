package com.schwab.orchestrator.core;

/**
 * Read-only snapshot of a stage's current output, decoupled from the JPA entity
 * so gates/policies/agents don't need a persistence-layer dependency.
 */
public record StageOutputView(StageType stageType, StageStatus status, String content, String contentHash) {
}
