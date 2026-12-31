package com.schwab.orchestrator.core;

import com.schwab.orchestrator.audit.AuditEventEntity;
import com.schwab.orchestrator.audit.AuditEventRepository;
import com.schwab.orchestrator.audit.AuditEventType;
import com.schwab.orchestrator.metrics.MetricsService;
import com.schwab.orchestrator.metrics.RunMetricsView;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:engine-test;DB_CLOSE_DELAY=-1")
class OrchestrationEngineTest {

    private static final String FEATURE_REQUEST =
            "Let people see how many times each short link has been clicked, broken down by day.";

    @Autowired
    private OrchestrationEngine engine;

    @Autowired
    private StageExecutionRepository stageExecutionRepository;

    @Autowired
    private AuditEventRepository auditEventRepository;

    @Autowired
    private MetricsService metricsService;

    @Test
    void run_stopsAtTheArchitectureApprovalGateBeforeAnyCodeIsProposed() {
        RunEntity run = engine.startRun("brownfield", FEATURE_REQUEST);

        assertThat(run.getStatus()).isEqualTo(RunStatus.BLOCKED_ON_APPROVAL);

        Map<StageType, StageStatus> statuses = statuses(run.getId());
        assertThat(statuses.get(StageType.REQUIREMENTS)).isEqualTo(StageStatus.PASSED);
        assertThat(statuses.get(StageType.ARCHITECTURE)).isEqualTo(StageStatus.BLOCKED_ON_APPROVAL);
        // Nothing downstream of the un-approved design may have run.
        assertThat(statuses.get(StageType.IMPLEMENTATION)).isEqualTo(StageStatus.PENDING);
        assertThat(statuses.get(StageType.TEST)).isEqualTo(StageStatus.PENDING);
        assertThat(statuses.get(StageType.DOCUMENTATION)).isEqualTo(StageStatus.PENDING);

        assertThat(eventTypes(run.getId())).contains(AuditEventType.APPROVAL_REQUESTED);
    }

    @Test
    void run_completesEveryStageOnceBothApprovalsAreGranted() {
        String runId = driveToCompletion("greenfield");

        Map<StageType, StageStatus> statuses = statuses(runId);
        assertThat(statuses.values()).allMatch(status -> status == StageStatus.PASSED);

        StageExecutionEntity release = execution(runId, StageType.RELEASE_READINESS);
        assertThat(release.getOutputContent()).contains("GO");
    }

    @Test
    void run_executesTestAndDocumentationFromTheSameImplementationRevision() {
        String runId = driveToCompletion("greenfield");

        StageExecutionEntity test = execution(runId, StageType.TEST);
        StageExecutionEntity documentation = execution(runId, StageType.DOCUMENTATION);

        // Both depend only on IMPLEMENTATION, so both must be keyed to the same upstream hash -
        // this is what makes dispatching them in parallel safe.
        assertThat(test.getInputHashSnapshot())
                .isNotNull()
                .isEqualTo(documentation.getInputHashSnapshot());
        assertThat(test.getStartedAt()).isNotNull();
        assertThat(documentation.getStartedAt()).isNotNull();
    }

    @Test
    void run_recordsAnOrderedAuditTrailLinkingEveryStageAndDecision() {
        String runId = driveToCompletion("brownfield");

        List<AuditEventEntity> events = auditEventRepository.findByRunIdOrderByTimestampAsc(runId);
        List<AuditEventType> types = events.stream().map(AuditEventEntity::getEventType).toList();

        assertThat(types).startsWith(AuditEventType.RUN_STARTED);
        assertThat(types).endsWith(AuditEventType.RUN_COMPLETED);
        assertThat(types).contains(AuditEventType.LLM_MODE_SELECTED, AuditEventType.STAGE_STARTED,
                AuditEventType.STAGE_COMPLETED, AuditEventType.APPROVAL_REQUESTED,
                AuditEventType.APPROVAL_GRANTED);

        // Every stage completion records the content hash it passed with, for traceability.
        assertThat(events.stream()
                .filter(e -> e.getEventType() == AuditEventType.STAGE_COMPLETED)
                .map(AuditEventEntity::getPayload))
                .isNotEmpty()
                .allSatisfy(payload -> assertThat(payload).contains("outputHash="));

        assertThat(events).isSortedAccordingTo(
                java.util.Comparator.comparing(AuditEventEntity::getTimestamp));
    }

    @Test
    void rejectingTheDesign_rollsBackTheStageAndRaisesItsRevision() {
        RunEntity run = engine.startRun("brownfield", FEATURE_REQUEST);
        String runId = run.getId();

        RunEntity afterRejection = engine.recordApproval(runId, StageType.ARCHITECTURE, false,
                "staff-engineer", "Analytics aggregation belongs in its own service, not UrlService.");

        StageExecutionEntity architecture = execution(runId, StageType.ARCHITECTURE);
        assertThat(architecture.getRevision()).isEqualTo(1);
        // Re-planned content needs a fresh sign-off; the old approval does not carry over.
        assertThat(architecture.getStatus()).isEqualTo(StageStatus.BLOCKED_ON_APPROVAL);
        assertThat(afterRejection.getStatus()).isEqualTo(RunStatus.BLOCKED_ON_APPROVAL);

        assertThat(eventTypes(runId)).contains(AuditEventType.APPROVAL_REJECTED,
                AuditEventType.STAGE_ROLLED_BACK, AuditEventType.STAGE_REPLANNED);
    }

    @Test
    void rejectingTheSameStageTwice_abortsTheRunOnceTheReplanBudgetIsSpent() {
        RunEntity run = engine.startRun("brownfield", FEATURE_REQUEST);
        String runId = run.getId();

        engine.recordApproval(runId, StageType.ARCHITECTURE, false, "staff-engineer", "first rejection");
        RunEntity aborted = engine.recordApproval(runId, StageType.ARCHITECTURE, false, "staff-engineer",
                "second rejection");

        assertThat(aborted.getStatus()).isEqualTo(RunStatus.ABORTED);
        assertThat(execution(runId, StageType.ARCHITECTURE).getStatus()).isEqualTo(StageStatus.FAILED);
        assertThat(eventTypes(runId)).contains(AuditEventType.RUN_ABORTED);
    }

    @Test
    void rejectingTheCodeChange_rollsBackEverythingDownstreamOfIt() {
        RunEntity run = engine.startRun("greenfield", FEATURE_REQUEST);
        String runId = run.getId();
        engine.recordApproval(runId, StageType.ARCHITECTURE, true, "staff-engineer", "design looks right");
        engine.recordApproval(runId, StageType.IMPLEMENTATION, false, "tech-lead", "needs input validation");

        // The design upstream of the rejected stage keeps its approval and stays passed...
        assertThat(execution(runId, StageType.ARCHITECTURE).getStatus()).isEqualTo(StageStatus.PASSED);
        assertThat(execution(runId, StageType.ARCHITECTURE).getRevision()).isZero();
        // ...while the rejected stage and all of its descendants are re-queued.
        assertThat(execution(runId, StageType.IMPLEMENTATION).getRevision()).isEqualTo(1);
        assertThat(statuses(runId).get(StageType.RELEASE_READINESS)).isEqualTo(StageStatus.PENDING);
    }

    @Test
    void approvingAStageThatIsNotAwaitingApproval_isRejectedAsAStateConflict() {
        RunEntity run = engine.startRun("greenfield", FEATURE_REQUEST);

        assertThatThrownBy(() -> engine.recordApproval(run.getId(), StageType.REQUIREMENTS, true, "qa", null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not awaiting approval");
    }

    @Test
    void metrics_reportAutonomyApprovalsAndStageTimingsForACompletedRun() {
        String runId = driveToCompletion("greenfield");

        RunMetricsView metrics = metricsService.forRun(runId);

        assertThat(metrics.status()).isEqualTo(RunStatus.PASSED);
        assertThat(metrics.stagesPassed()).isEqualTo(StageType.values().length);
        assertThat(metrics.stagesTotal()).isEqualTo(StageType.values().length);
        assertThat(metrics.approvalsRequested()).isEqualTo(2);
        assertThat(metrics.approvalsGranted()).isEqualTo(2);
        assertThat(metrics.approvalsRejected()).isZero();
        assertThat(metrics.retryCount()).isZero();
        assertThat(metrics.rollbackCount()).isZero();
        assertThat(metrics.llmMode()).contains("template-deterministic");
        assertThat(metrics.autonomyRate()).isBetween(0.0, 1.0);
        assertThat(metrics.totalDurationMs()).isNotNegative();
        assertThat(metrics.stages().keySet()).containsExactlyInAnyOrder(StageType.values());
    }

    @Test
    void metrics_countInterventionsForARunThatNeededRework() {
        RunEntity run = engine.startRun("brownfield", FEATURE_REQUEST);
        engine.recordApproval(run.getId(), StageType.ARCHITECTURE, false, "staff-engineer", "rework the design");
        engine.recordApproval(run.getId(), StageType.ARCHITECTURE, true, "staff-engineer", "better");
        engine.recordApproval(run.getId(), StageType.IMPLEMENTATION, true, "tech-lead", "ship it");

        RunMetricsView metrics = metricsService.forRun(run.getId());

        assertThat(metrics.approvalsRejected()).isEqualTo(1);
        assertThat(metrics.rollbackCount()).isPositive();
        assertThat(metrics.replanCount()).isPositive();
        assertThat(metricsService.pipeline().totalRuns()).isPositive();
    }

    private String driveToCompletion(String scenarioTag) {
        RunEntity run = engine.startRun(scenarioTag, FEATURE_REQUEST);
        engine.recordApproval(run.getId(), StageType.ARCHITECTURE, true, "staff-engineer", "design approved");
        RunEntity completed = engine.recordApproval(run.getId(), StageType.IMPLEMENTATION, true, "tech-lead",
                "code change approved");
        assertThat(completed.getStatus()).isEqualTo(RunStatus.PASSED);
        return run.getId();
    }

    private Map<StageType, StageStatus> statuses(String runId) {
        return stageExecutionRepository.findByRunId(runId).stream()
                .collect(Collectors.toMap(StageExecutionEntity::getStageType,
                        StageExecutionEntity::getStatus));
    }

    private StageExecutionEntity execution(String runId, StageType stageType) {
        return stageExecutionRepository.findByRunIdAndStageType(runId, stageType).orElseThrow();
    }

    private List<AuditEventType> eventTypes(String runId) {
        return auditEventRepository.findByRunIdOrderByTimestampAsc(runId).stream()
                .map(AuditEventEntity::getEventType)
                .toList();
    }
}
