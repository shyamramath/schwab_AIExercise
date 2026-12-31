package com.schwab.orchestrator.checkpoint;

import com.schwab.orchestrator.core.Phase;
import com.schwab.orchestrator.core.RunStatus;
import com.schwab.orchestrator.core.StageType;

import java.time.Instant;
import java.util.List;

/**
 * The portable record of a run at a point in time. The H2 database is this deployment's working
 * state; this is what gets committed, so the history of a run is readable from the repository
 * alone - by a reviewer, by an auditor, or by a different machine entirely.
 */
public record RunSnapshot(String runId, String scenarioTag, String featureRequest, RunStatus status,
                           Phase phase, String phaseIntent, Instant capturedAt, Instant runCreatedAt,
                           Instant runCompletedAt, List<StageSnapshot> stages,
                           List<ClarificationSnapshot> clarifications, List<ApprovalSnapshot> approvals,
                           List<EventSnapshot> auditTrail) {

    public record StageSnapshot(StageType stage, Phase phase, String status, int attemptCount, int revision,
                                 int clarificationRounds, String outputHash, String inputHashSnapshot,
                                 Instant startedAt, Instant completedAt, List<String> producedFiles) {
    }

    public record ClarificationSnapshot(StageType askedBy, int stageRevision, String question,
                                         String whyItMatters, String answer, String answeredBy,
                                         Instant raisedAt, Instant answeredAt) {
    }

    public record ApprovalSnapshot(StageType stage, int stageRevision, String decision, String approver,
                                   String comment, String approvedOutputHash, Instant requestedAt,
                                   Instant decidedAt) {
    }

    public record EventSnapshot(Long id, Instant timestamp, StageType stage, String eventType,
                                 String message, Long causedByEventId) {
    }
}
