package com.schwab.orchestrator.api;

import com.schwab.orchestrator.approval.ApprovalEntity;
import com.schwab.orchestrator.core.Phase;
import com.schwab.orchestrator.core.RunEntity;
import com.schwab.orchestrator.core.RunStatus;
import com.schwab.orchestrator.core.StageExecutionEntity;
import com.schwab.orchestrator.core.StageType;

import java.time.Instant;
import java.util.List;

public record RunResponse(String runId, String scenarioTag, String featureRequest, RunStatus status,
                           Phase phase, String phaseIntent, Instant createdAt, Instant completedAt,
                           List<StageResponse> stages, List<PendingApprovalResponse> pendingApprovals) {

    public record StageResponse(StageType stage, Phase phase, String status, int attemptCount, int revision,
                                 String outputHash, Instant startedAt, Instant completedAt, String output) {
    }

    public record PendingApprovalResponse(StageType stage, int revision, String outputHash, Instant requestedAt,
                                           String awaitingDecisionFrom) {
    }

    public static StageResponse toStageResponse(StageExecutionEntity execution, boolean includeOutput) {
        return new StageResponse(execution.getStageType(), execution.getStageType().phase(),
                execution.getStatus().name(),
                execution.getAttemptCount(), execution.getRevision(), execution.getOutputHash(),
                execution.getStartedAt(), execution.getCompletedAt(),
                includeOutput ? execution.getOutputContent() : null);
    }

    public static PendingApprovalResponse toPendingApproval(ApprovalEntity approval) {
        return new PendingApprovalResponse(approval.getStageType(), approval.getStageRevision(),
                approval.getApprovedOutputHash(), approval.getRequestedAt(), "any authorized reviewer");
    }

    public static RunResponse of(RunEntity run, List<StageExecutionEntity> executions,
                                  List<ApprovalEntity> pending, Phase phase, boolean includeOutput) {
        return new RunResponse(run.getId(), run.getScenarioTag(), run.getFeatureRequest(), run.getStatus(),
                phase, phase.intent(), run.getCreatedAt(), run.getCompletedAt(),
                executions.stream()
                        .sorted(java.util.Comparator.comparing(StageExecutionEntity::getStageType))
                        .map(e -> toStageResponse(e, includeOutput))
                        .toList(),
                pending.stream().map(RunResponse::toPendingApproval).toList());
    }
}
