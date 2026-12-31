package com.schwab.orchestrator.api;

import com.schwab.orchestrator.approval.ApprovalDecision;
import com.schwab.orchestrator.approval.ApprovalEntity;
import com.schwab.orchestrator.approval.ApprovalService;
import com.schwab.orchestrator.audit.AuditEventRepository;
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
    private final AuditEventRepository auditEventRepository;
    private final MetricsService metricsService;

    public RunController(OrchestrationEngine engine, RunRepository runRepository,
                          StageExecutionRepository stageExecutionRepository, RunStateService runStateService,
                          ApprovalService approvalService, AuditEventRepository auditEventRepository,
                          MetricsService metricsService) {
        this.engine = engine;
        this.runRepository = runRepository;
        this.stageExecutionRepository = stageExecutionRepository;
        this.runStateService = runStateService;
        this.approvalService = approvalService;
        this.auditEventRepository = auditEventRepository;
        this.metricsService = metricsService;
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

    /** Re-ticks a run - useful after an external change, and a no-op for a settled run. */
    @PostMapping("/{runId}/advance")
    public RunResponse advance(@PathVariable String runId) {
        return view(engine.advance(runId), false);
    }

    @GetMapping("/{runId}/audit")
    public List<AuditEventResponse> audit(@PathVariable String runId) {
        runStateService.requireRun(runId);
        return auditEventRepository.findByRunIdOrderByTimestampAsc(runId).stream()
                .map(AuditEventResponse::from)
                .toList();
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
        return RunResponse.of(run, stageExecutionRepository.findByRunId(run.getId()), pending, includeOutput);
    }
}
