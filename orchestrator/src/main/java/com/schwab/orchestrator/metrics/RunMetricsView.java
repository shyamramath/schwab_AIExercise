package com.schwab.orchestrator.metrics;

import com.schwab.orchestrator.core.RunStatus;
import com.schwab.orchestrator.core.StageType;

import java.util.List;
import java.util.Map;

/**
 * Per-run observability. {@code autonomyRate} is the share of this run's stages that passed on
 * their first attempt, at their original revision, with no human decision recorded against them -
 * i.e. how much of the run the system drove on its own.
 */
public record RunMetricsView(String runId, String scenarioTag, RunStatus status, String llmMode,
                              long totalDurationMs, int stagesPassed, int stagesTotal, int totalAgentAttempts,
                              int retryCount, int rollbackCount, int replanCount, int policyViolationCount,
                              int highSeverityViolationCount, int approvalsRequested, int approvalsGranted,
                              int approvalsRejected, double autonomyRate,
                              Map<StageType, StageMetricsView> stages) {

    public record StageMetricsView(StageType stageType, String status, int attemptCount, int revision,
                                    Long durationMs, List<String> gateFailures) {
    }
}
