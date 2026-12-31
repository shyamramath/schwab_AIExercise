package com.schwab.orchestrator.metrics;

import com.schwab.orchestrator.core.RunStatus;
import com.schwab.orchestrator.core.StageType;

import java.util.Map;

/** Fleet-wide rollup across every run the orchestrator has executed. */
public record PipelineMetricsView(int totalRuns, Map<RunStatus, Long> runsByStatus, double meanRunDurationMs,
                                   double meanAutonomyRate, long totalPolicyViolations,
                                   long totalHumanDecisions, Map<StageType, Double> meanStageDurationMs,
                                   Map<StageType, Long> gateFailuresByStage) {
}
