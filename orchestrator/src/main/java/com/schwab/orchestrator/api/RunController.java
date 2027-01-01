package com.schwab.orchestrator.api;

import com.schwab.orchestrator.approval.ApprovalDecision;
import com.schwab.orchestrator.approval.ApprovalEntity;
import com.schwab.orchestrator.approval.ApprovalService;
import com.schwab.orchestrator.audit.AuditEventRepository;
import com.schwab.orchestrator.checkpoint.CheckpointService;
import com.schwab.orchestrator.checkpoint.RunSnapshot;
import com.schwab.orchestrator.clarification.ClarificationEntity;
import com.schwab.orchestrator.clarification.ClarificationService;
import com.schwab.orchestrator.core.OrchestrationEngine;
import com.schwab.orchestrator.core.RunEntity;
import com.schwab.orchestrator.core.RunRepository;
import com.schwab.orchestrator.core.RunStateService;
import com.schwab.orchestrator.core.StageExecutionEntity;
import com.schwab.orchestrator.core.StageExecutionRepository;
import com.schwab.orchestrator.core.StageType;
import com.schwab.orchestrator.metrics.MetricsService;
import com.schwab.orchestrator.metrics.PipelineMetricsView;
import com.schwab.orchestrator.metrics.RunMetricsView;
import com.schwab.orchestrator.report.RunReportService;
import com.schwab.orchestrator.workspace.ChangeApplier;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Operator surface for the orchestrator: start a run, inspect its stage-by-stage state, read the
 * audit trail, record a human approval decision, and read metrics.
 */
@RestController
@RequestMapping("/api/runs")
public class RunController {

    private final OrchestrationEngine engine;
    private final RunRepository runRepository;
    private final StageExecutionRepository stageExecutionRepository;
    private final RunStateService runStateService;
    private final ApprovalService approvalService;
    private final ClarificationService clarificationService;
    private final AuditEventRepository auditEventRepository;
    private final MetricsService metricsService;
    private final ChangeApplier changeApplier;
    private final CheckpointService checkpointService;
    private final RunReportService runReportService;

    public RunController(OrchestrationEngine engine, RunRepository runRepository,
                          StageExecutionRepository stageExecutionRepository, RunStateService runStateService,
                          ApprovalService approvalService, ClarificationService clarificationService,
                          AuditEventRepository auditEventRepository,
                          MetricsService metricsService, ChangeApplier changeApplier,
                          CheckpointService checkpointService, RunReportService runReportService) {
        this.engine = engine;
        this.runRepository = runRepository;
        this.stageExecutionRepository = stageExecutionRepository;
        this.runStateService = runStateService;
        this.approvalService = approvalService;
        this.clarificationService = clarificationService;
        this.auditEventRepository = auditEventRepository;
        this.metricsService = metricsService;
        this.changeApplier = changeApplier;
        this.checkpointService = checkpointService;
        this.runReportService = runReportService;
    }

    @PostMapping
    public ResponseEntity<RunResponse> start(@Valid @RequestBody StartRunRequest request) {
        RunEntity run = engine.startRun(request.scenarioTag(), request.featureRequest());
        return ResponseEntity.status(HttpStatus.CREATED).body(view(run, false));
    }

    @GetMapping
    public List<RunResponse> list() {
        return runRepository.findAll().stream().map(run -> view(run, false)).toList();
    }

    @GetMapping("/{runId}")
    public RunResponse get(@PathVariable String runId,
                            @RequestParam(defaultValue = "false") boolean includeOutput) {
        return view(runStateService.requireRun(runId), includeOutput);
    }

    @GetMapping("/{runId}/stages/{stage}")
    public RunResponse.StageResponse stage(@PathVariable String runId, @PathVariable StageType stage) {
        StageExecutionEntity execution = stageExecutionRepository.findByRunIdAndStageType(runId, stage)
                .orElseThrow(() -> new IllegalStateException(
                        "Run " + runId + " has no execution record for stage " + stage));
        return RunResponse.toStageResponse(execution, true);
    }

    /** Records a human sign-off (or rejection) and resumes the run. */
    @PostMapping("/{runId}/approvals")
    public RunResponse approve(@PathVariable String runId, @Valid @RequestBody ApprovalDecisionRequest request) {
        RunEntity run = engine.recordApproval(runId, request.stage(), request.approved(), request.approver(),
                request.comment());
        return view(run, false);
    }

    /** Questions agents have raised on this run, answered and unanswered. */
    @GetMapping("/{runId}/questions")
    public List<ClarificationResponse> questions(@PathVariable String runId,
                                                  @RequestParam(defaultValue = "false") boolean openOnly) {
        runStateService.requireRun(runId);
        List<ClarificationEntity> clarifications = openOnly
                ? clarificationService.openFor(runId)
                : clarificationService.forRun(runId);
        return clarifications.stream().map(ClarificationResponse::from).toList();
    }

    /**
     * Answers questions an agent is waiting on. Once a stage's last question is answered the run
     * resumes on its own, re-running that stage with the answers in context.
     */
    @PostMapping("/{runId}/answers")
    public RunResponse answer(@PathVariable String runId, @Valid @RequestBody AnswerRequest request) {
        RunEntity run = null;
        for (AnswerRequest.Answer answer : request.answers()) {
            run = engine.recordAnswer(runId, answer.questionId(), answer.answer(), request.answeredBy());
        }
        return view(run == null ? runStateService.requireRun(runId) : run, false);
    }

    /**
     * Writes the run's produced files into the repository. Separate from the run on purpose: a
     * completed run never applies itself, and this refuses anything not PASSED and approved.
     */
    @PostMapping("/{runId}/apply")
    public AppliedChangeResponse apply(@PathVariable String runId) {
        List<String> written = changeApplier.apply(runId);
        return new AppliedChangeResponse(runId, written.size(), written);
    }

    /** Re-ticks a run - useful after an external change, and a no-op for a settled run. */
    @PostMapping("/{runId}/advance")
    public RunResponse advance(@PathVariable String runId) {
        return view(engine.advance(runId), false);
    }

    /** The committed state snapshot for this run: stages, questions, approvals, and audit trail. */
    @GetMapping("/{runId}/checkpoint")
    public RunSnapshot checkpoint(@PathVariable String runId) {
        runStateService.requireRun(runId);
        return checkpointService.snapshot(runId);
    }

    @GetMapping("/{runId}/audit")
    public List<AuditEventResponse> audit(@PathVariable String runId) {
        runStateService.requireRun(runId);
        return auditEventRepository.findByRunIdOrderByTimestampAsc(runId).stream()
                .map(AuditEventResponse::from)
                .toList();
    }

    /**
     * A readable account of the run, phase by phase. Deliberately does not pre-check that the run is
     * in the database: the report falls back to the committed snapshot, so a run whose rows are long
     * gone is still reportable from the repository alone.
     */
    @GetMapping(value = "/{runId}/report", produces = "text/markdown;charset=UTF-8")
    public String report(@PathVariable String runId) {
        return runReportService.render(runId);
    }

    @GetMapping("/{runId}/metrics")
    public RunMetricsView metrics(@PathVariable String runId) {
        return metricsService.forRun(runId);
    }

    @GetMapping("/metrics/summary")
    public PipelineMetricsView summary() {
        return metricsService.pipeline();
    }

    private RunResponse view(RunEntity run, boolean includeOutput) {
        List<ApprovalEntity> pending = approvalService.forRun(run.getId()).stream()
                .filter(a -> a.getDecision() == ApprovalDecision.PENDING)
                .toList();
        List<StageExecutionEntity> executions = stageExecutionRepository.findByRunId(run.getId());
        return RunResponse.of(run, executions, pending, checkpointService.currentPhase(executions),
                includeOutput);
    }
}
