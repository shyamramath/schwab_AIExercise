package com.schwab.orchestrator.metrics;

import com.schwab.orchestrator.approval.ApprovalDecision;
import com.schwab.orchestrator.approval.ApprovalEntity;
import com.schwab.orchestrator.approval.ApprovalService;
import com.schwab.orchestrator.audit.AuditEventEntity;
import com.schwab.orchestrator.audit.AuditEventRepository;
import com.schwab.orchestrator.audit.AuditEventType;
import com.schwab.orchestrator.core.RunEntity;
import com.schwab.orchestrator.core.RunRepository;
import com.schwab.orchestrator.core.RunStatus;
import com.schwab.orchestrator.core.StageExecutionEntity;
import com.schwab.orchestrator.core.StageExecutionRepository;
import com.schwab.orchestrator.core.StageStatus;
import com.schwab.orchestrator.core.StageType;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Derives metrics from the persisted run state and the audit trail rather than from a parallel
 * counter set, so the numbers can never drift from the events they describe.
 */
@Service
public class MetricsService {

    private final RunRepository runRepository;
    private final StageExecutionRepository stageExecutionRepository;
    private final AuditEventRepository auditEventRepository;
    private final ApprovalService approvalService;

    public MetricsService(RunRepository runRepository, StageExecutionRepository stageExecutionRepository,
                           AuditEventRepository auditEventRepository, ApprovalService approvalService) {
        this.runRepository = runRepository;
        this.stageExecutionRepository = stageExecutionRepository;
        this.auditEventRepository = auditEventRepository;
        this.approvalService = approvalService;
    }

    public RunMetricsView forRun(String runId) {
        RunEntity run = runRepository.findById(runId)
                .orElseThrow(() -> new com.schwab.orchestrator.core.RunNotFoundException(runId));
        List<StageExecutionEntity> executions = stageExecutionRepository.findByRunId(runId);
        List<AuditEventEntity> events = auditEventRepository.findByRunIdOrderByTimestampAsc(runId);
        List<ApprovalEntity> approvals = approvalService.forRun(runId);

        int retryCount = count(events, AuditEventType.STAGE_RETRIED);
        int rollbackCount = count(events, AuditEventType.STAGE_ROLLED_BACK);
        int replanCount = count(events, AuditEventType.STAGE_REPLANNED);
        int violations = count(events, AuditEventType.POLICY_VIOLATION);
        int highSeverity = (int) events.stream()
                .filter(e -> e.getEventType() == AuditEventType.POLICY_VIOLATION)
                .filter(e -> e.getMessage() != null && e.getMessage().startsWith("[HIGH]"))
                .count();
        int humanDecisions = (int) approvals.stream()
                .filter(a -> a.getDecision() != ApprovalDecision.PENDING)
                .count();

        Map<StageType, RunMetricsView.StageMetricsView> stages = new EnumMap<>(StageType.class);
        for (StageExecutionEntity execution : executions) {
            stages.put(execution.getStageType(), new RunMetricsView.StageMetricsView(
                    execution.getStageType(),
                    execution.getStatus().name(),
                    execution.getAttemptCount(),
                    execution.getRevision(),
                    durationMs(execution.getStartedAt(), execution.getCompletedAt()),
                    gateFailuresFor(events, execution.getStageType())));
        }

        int totalAttempts = executions.stream().mapToInt(StageExecutionEntity::getAttemptCount).sum();
        // Counted per stage rather than per event: one human rejection cascades into a rollback of
        // every downstream stage, and charging each of those separately would misreport a single
        // intervention as many. A stage is "autonomous" if it passed first try, at its original
        // revision, with no human decision recorded against it.
        Set<StageType> stagesWithDecisions = approvals.stream()
                .filter(a -> a.getDecision() != ApprovalDecision.PENDING)
                .map(ApprovalEntity::getStageType)
                .collect(Collectors.toSet());
        long autonomousStages = executions.stream()
                .filter(e -> e.getStatus() == StageStatus.PASSED)
                .filter(e -> e.getRevision() == 0 && e.getAttemptCount() <= 1)
                .filter(e -> !stagesWithDecisions.contains(e.getStageType()))
                .count();
        double autonomyRate = executions.isEmpty() ? 0.0 : (double) autonomousStages / executions.size();

        String llmMode = events.stream()
                .filter(e -> e.getEventType() == AuditEventType.LLM_MODE_SELECTED)
                .map(AuditEventEntity::getMessage)
                .findFirst()
                .orElse("unknown");

        long duration = durationOrElapsed(run);

        return new RunMetricsView(
                run.getId(), run.getScenarioTag(), run.getStatus(), llmMode, duration,
                (int) executions.stream().filter(e -> e.getStatus() == StageStatus.PASSED).count(),
                executions.size(), totalAttempts, retryCount, rollbackCount, replanCount, violations,
                highSeverity,
                approvals.size(),
                (int) approvals.stream().filter(a -> a.getDecision() == ApprovalDecision.GRANTED).count(),
                (int) approvals.stream().filter(a -> a.getDecision() == ApprovalDecision.REJECTED).count(),
                round(autonomyRate), stages);
    }

    public PipelineMetricsView pipeline() {
        List<RunEntity> runs = runRepository.findAll();
        if (runs.isEmpty()) {
            return new PipelineMetricsView(0, Map.of(), 0.0, 0.0, 0L, 0L, Map.of(), Map.of());
        }

        List<RunMetricsView> perRun = runs.stream().map(r -> forRun(r.getId())).toList();

        Map<StageType, List<Long>> durations = new EnumMap<>(StageType.class);
        Map<StageType, Long> gateFailures = new EnumMap<>(StageType.class);
        for (RunMetricsView metrics : perRun) {
            metrics.stages().forEach((stage, view) -> {
                if (view.durationMs() != null) {
                    durations.computeIfAbsent(stage, s -> new ArrayList<>()).add(view.durationMs());
                }
                gateFailures.merge(stage, (long) view.gateFailures().size(), Long::sum);
            });
        }

        return new PipelineMetricsView(
                runs.size(),
                runs.stream().collect(Collectors.groupingBy(RunEntity::getStatus, Collectors.counting())),
                round(perRun.stream().mapToLong(RunMetricsView::totalDurationMs).average().orElse(0.0)),
                round(perRun.stream().mapToDouble(RunMetricsView::autonomyRate).average().orElse(0.0)),
                perRun.stream().mapToLong(RunMetricsView::policyViolationCount).sum(),
                perRun.stream().mapToLong(m -> m.approvalsGranted() + m.approvalsRejected()).sum(),
                durations.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey,
                        e -> round(e.getValue().stream().mapToLong(Long::longValue).average().orElse(0.0)))),
                gateFailures);
    }

    private static List<String> gateFailuresFor(List<AuditEventEntity> events, StageType stageType) {
        return events.stream()
                .filter(e -> e.getStageType() == stageType)
                .filter(e -> e.getEventType() == AuditEventType.STAGE_RETRIED
                        || e.getEventType() == AuditEventType.STAGE_FAILED)
                .map(AuditEventEntity::getMessage)
                .toList();
    }

    private static int count(List<AuditEventEntity> events, AuditEventType type) {
        return (int) events.stream().filter(e -> e.getEventType() == type).count();
    }

    private static Long durationMs(Instant start, Instant end) {
        return start == null || end == null ? null : Duration.between(start, end).toMillis();
    }

    private static long durationOrElapsed(RunEntity run) {
        Instant end = run.getCompletedAt() != null ? run.getCompletedAt() : Instant.now();
        return Duration.between(run.getCreatedAt(), end).toMillis();
    }

    private static double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
