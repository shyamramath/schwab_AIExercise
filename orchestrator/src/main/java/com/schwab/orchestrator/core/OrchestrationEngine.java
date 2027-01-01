package com.schwab.orchestrator.core;

import com.schwab.orchestrator.agent.Agent;
import com.schwab.orchestrator.agent.AgentCatalog;
import com.schwab.orchestrator.agent.AgentContext;
import com.schwab.orchestrator.agent.AgentOutput;
import com.schwab.orchestrator.approval.ApprovalService;
import com.schwab.orchestrator.audit.AuditEventType;
import com.schwab.orchestrator.checkpoint.CheckpointService;
import com.schwab.orchestrator.clarification.ClarificationParser;
import com.schwab.orchestrator.clarification.ClarificationQuestion;
import com.schwab.orchestrator.clarification.ClarificationService;
import com.schwab.orchestrator.audit.AuditLogger;
import com.schwab.orchestrator.config.OrchestratorProperties;
import com.schwab.orchestrator.gate.GateContext;
import com.schwab.orchestrator.gate.GateResult;
import com.schwab.orchestrator.gate.PolicyEngine;
import com.schwab.orchestrator.gate.PolicyViolation;
import com.schwab.orchestrator.llm.LlmCallException;
import com.schwab.orchestrator.llm.LlmClient;
import com.schwab.orchestrator.replan.ReplanService;
import com.schwab.orchestrator.report.RunReportService;
import com.schwab.orchestrator.verify.BuildVerifier;
import com.schwab.orchestrator.verify.VerificationResult;
import com.schwab.orchestrator.retry.RollbackManager;
import com.schwab.orchestrator.workspace.ArtifactWriter;
import com.schwab.orchestrator.workspace.ProposedChangeParser;
import com.schwab.orchestrator.workspace.ProposedFile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The scheduler. A run is advanced by repeated ticks; on each tick the engine reconciles the
 * run's persisted state and takes whatever action that state implies - apply a human decision,
 * re-plan a stage whose inputs went stale, or dispatch every stage whose dependencies are now
 * satisfied. Execution is therefore graph-driven rather than a fixed forward chain: stages with
 * no dependency between them (TEST and DOCUMENTATION) are dispatched together, and a rollback
 * can push the run backwards before it moves forward again.
 *
 * <p>Agent invocation (the slow, parallel part) happens on {@code stageExecutor} and returns a
 * pure {@link StageAttemptOutcome}; all persistence and auditing happens back on the calling
 * thread, so no JPA state is shared across threads.
 */
@Service
public class OrchestrationEngine {

    private static final Logger log = LoggerFactory.getLogger(OrchestrationEngine.class);

    /** Guards against a pathological state machine spinning forever; a healthy run settles in well under this. */
    private static final int MAX_TICKS = 64;

    private final RunRepository runRepository;
    private final StageExecutionRepository stageExecutionRepository;
    private final RunStateService runStateService;
    private final PolicyEngine policyEngine;
    private final ApprovalService approvalService;
    private final ClarificationService clarificationService;
    private final AuditLogger auditLogger;
    private final RollbackManager rollbackManager;
    private final ReplanService replanService;
    private final ArtifactWriter artifactWriter;
    private final CheckpointService checkpointService;
    private final RunReportService runReportService;
    private final BuildVerifier buildVerifier;
    private final OrchestratorProperties properties;
    private final ExecutorService stageExecutor;
    private final LlmClient llmClient;
    private final AgentCatalog agentCatalog;
    private final Map<StageType, StageNode> nodesByType;

    public OrchestrationEngine(RunRepository runRepository,
                                StageExecutionRepository stageExecutionRepository,
                                RunStateService runStateService,
                                PolicyEngine policyEngine,
                                ApprovalService approvalService,
                                ClarificationService clarificationService,
                                AuditLogger auditLogger,
                                RollbackManager rollbackManager,
                                ReplanService replanService,
                                ArtifactWriter artifactWriter,
                                CheckpointService checkpointService,
                                RunReportService runReportService,
                                BuildVerifier buildVerifier,
                                OrchestratorProperties properties,
                                ExecutorService stageExecutor,
                                LlmClient llmClient,
                                AgentCatalog agentCatalog) {
        this.runRepository = runRepository;
        this.stageExecutionRepository = stageExecutionRepository;
        this.runStateService = runStateService;
        this.policyEngine = policyEngine;
        this.approvalService = approvalService;
        this.clarificationService = clarificationService;
        this.auditLogger = auditLogger;
        this.rollbackManager = rollbackManager;
        this.replanService = replanService;
        this.artifactWriter = artifactWriter;
        this.checkpointService = checkpointService;
        this.runReportService = runReportService;
        this.buildVerifier = buildVerifier;
        this.properties = properties;
        this.stageExecutor = stageExecutor;
        this.llmClient = llmClient;
        this.agentCatalog = agentCatalog;
        this.nodesByType = DagDefinition.defaultPipeline().stream()
                .collect(Collectors.toMap(StageNode::type, Function.identity()));
    }

    public RunEntity startRun(String scenarioTag, String featureRequest) {
        String runId = "run-" + UUID.randomUUID().toString().substring(0, 8);
        RunEntity run = runRepository.save(
                new RunEntity(runId, scenarioTag, featureRequest, RunStatus.RUNNING, Instant.now()));

        for (StageNode node : DagDefinition.defaultPipeline()) {
            stageExecutionRepository.save(new StageExecutionEntity(runId, node.type(), StageStatus.PENDING));
        }

        auditLogger.log(runId, null, AuditEventType.RUN_STARTED,
                "Run started for scenario '" + scenarioTag + "'", featureRequest, null);
        auditLogger.log(runId, null, AuditEventType.LLM_MODE_SELECTED,
                "Agents are backed by: " + llmClient.mode());

        return advance(runId);
    }

    /** Drives the run as far as it can go without further human input. */
    public RunEntity advance(String runId) {
        for (int tick = 0; tick < MAX_TICKS; tick++) {
            RunEntity run = runStateService.requireRun(runId);
            if (isTerminal(run.getStatus())) {
                return run;
            }

            if (resumeAnsweredClarifications(runId)) {
                continue;
            }
            if (applyGrantedApprovals(runId) || applyRejectedApprovals(runId)) {
                continue;
            }
            if (replanService.detectAndReplan(runId)) {
                continue;
            }

            List<StageExecutionEntity> executions = stageExecutionRepository.findByRunId(runId);
            Map<StageType, StageExecutionEntity> byType = index(executions);
            List<StageNode> ready = readyNodes(byType);

            if (ready.isEmpty()) {
                RunEntity settled = settle(run, byType);
                checkpointService.capture(runId, checkpointReason(settled, byType));
                runReportService.write(runId);
                return settled;
            }
            dispatch(run, ready, byType, executions);
        }
        throw new IllegalStateException(
                "Run " + runId + " did not settle within " + MAX_TICKS + " scheduling ticks");
    }

    /** Records a human decision on a stage awaiting sign-off, then advances the run. */
    public RunEntity recordApproval(String runId, StageType stageType, boolean approved, String approver,
                                     String comment) {
        StageExecutionEntity execution = requireExecution(runId, stageType);
        if (execution.getStatus() != StageStatus.BLOCKED_ON_APPROVAL) {
            throw new IllegalStateException("Stage " + stageType + " of run " + runId
                    + " is not awaiting approval (current status: " + execution.getStatus() + ")");
        }
        approvalService.decide(runId, stageType, execution.getRevision(), approved, approver, comment);
        return advance(runId);
    }

    /** Records a human's answer to a question an agent raised, then advances the run. */
    public RunEntity recordAnswer(String runId, Long clarificationId, String answer, String answeredBy) {
        runStateService.requireRun(runId);
        clarificationService.answer(runId, clarificationId, answer, answeredBy);
        return advance(runId);
    }

    // --- tick actions -------------------------------------------------------------------

    /**
     * A stage holding for an answer resumes once every question it raised has one. It re-runs at
     * the same revision - this is not a re-plan, it is the same piece of work done again now that
     * the agent has the information it said it was missing.
     */
    private boolean resumeAnsweredClarifications(String runId) {
        for (StageExecutionEntity execution : stageExecutionRepository.findByRunId(runId)) {
            if (execution.getStatus() != StageStatus.BLOCKED_ON_CLARIFICATION
                    || clarificationService.hasOpenQuestions(runId, execution.getStageType(),
                    execution.getRevision())) {
                continue;
            }
            execution.setStatus(StageStatus.PENDING);
            stageExecutionRepository.save(execution);
            auditLogger.log(runId, execution.getStageType(), AuditEventType.STAGE_REPLANNED,
                    "Every question answered; re-running this stage with the answers in context "
                            + "(clarification round " + execution.getClarificationRounds() + ")");
            RunEntity run = runStateService.requireRun(runId);
            run.setStatus(RunStatus.RUNNING);
            runRepository.save(run);
            return true;
        }
        return false;
    }

    private boolean applyGrantedApprovals(String runId) {
        for (StageExecutionEntity execution : stageExecutionRepository.findByRunId(runId)) {
            if (execution.getStatus() != StageStatus.BLOCKED_ON_APPROVAL
                    || !approvalService.isGranted(runId, execution.getStageType(), execution.getRevision())) {
                continue;
            }
            StageNode node = nodesByType.get(execution.getStageType());
            RunView snapshot = runStateService.snapshot(runId);
            GateResult exit = node.exitGate().evaluate(new GateContext(snapshot, execution.getStageType(), true,
                    gateViolations(execution.getStageType(), execution.getOutputContent(), snapshot,
                            approvedStages(runId))));

            if (exit.passed()) {
                markPassed(runId, execution, node, "approved by human reviewer");
            } else {
                // Approved, but the output still fails its own exit gate - re-plan rather than release it.
                auditLogger.log(runId, execution.getStageType(), AuditEventType.STAGE_FAILED,
                        "Exit gate still failing after approval: " + exit.reason());
                replanOrFail(runId, execution, node, exit.reason());
            }
            return true;
        }
        return false;
    }

    private boolean applyRejectedApprovals(String runId) {
        for (StageExecutionEntity execution : stageExecutionRepository.findByRunId(runId)) {
            if (execution.getStatus() != StageStatus.BLOCKED_ON_APPROVAL
                    || !approvalService.isRejected(runId, execution.getStageType(), execution.getRevision())) {
                continue;
            }
            StageNode node = nodesByType.get(execution.getStageType());
            replanOrFail(runId, execution, node, "human reviewer rejected this output");
            return true;
        }
        return false;
    }

    private List<StageNode> readyNodes(Map<StageType, StageExecutionEntity> byType) {
        List<StageNode> ready = new ArrayList<>();
        for (StageNode node : DagDefinition.defaultPipeline()) {
            StageExecutionEntity execution = byType.get(node.type());
            if (execution == null || execution.getStatus() != StageStatus.PENDING) {
                continue;
            }
            boolean dependenciesSatisfied = node.dependsOn().stream()
                    .allMatch(dep -> {
                        StageExecutionEntity depExecution = byType.get(dep);
                        return depExecution != null && depExecution.getStatus() == StageStatus.PASSED;
                    });
            if (dependenciesSatisfied) {
                ready.add(node);
            }
        }
        return ready;
    }

    private void dispatch(RunEntity run, List<StageNode> ready, Map<StageType, StageExecutionEntity> byType,
                           List<StageExecutionEntity> executions) {
        RunView snapshot = runStateService.snapshot(run, executions);
        List<StageNode> dispatchable = new ArrayList<>();
        // Approval state is resolved here, on the scheduling thread, so the parallel stage tasks
        // never need to touch the repositories.
        Map<StageType, Boolean> approvedByStage = new EnumMap<>(StageType.class);
        Set<StageType> approvedStages = approvedStages(run.getId());
        Map<StageType, Integer> clarificationRounds = new EnumMap<>(StageType.class);

        for (StageNode node : ready) {
            StageExecutionEntity execution = byType.get(node.type());
            boolean approved = approvalService.isGranted(run.getId(), node.type(), execution.getRevision());
            approvedByStage.put(node.type(), approved);
            clarificationRounds.put(node.type(), execution.getClarificationRounds());
            GateResult entry = node.entryGate()
                    .evaluate(new GateContext(snapshot, node.type(), approved, List.of()));
            if (!entry.passed()) {
                applyOutcome(run, node, execution,
                        StageAttemptOutcome.entryGateFailed(node.type(), entry.reason()));
                continue;
            }
            execution.setStatus(StageStatus.RUNNING);
            execution.setStartedAt(Instant.now());
            stageExecutionRepository.save(execution);
            auditLogger.log(run.getId(), node.type(), AuditEventType.STAGE_STARTED,
                    "Entry gate passed; dispatching " + agentCatalog.forStage(node.type()).getClass().getSimpleName()
                            + " (revision " + execution.getRevision() + ")");
            dispatchable.add(node);
        }

        if (dispatchable.isEmpty()) {
            return;
        }
        if (dispatchable.size() > 1) {
            log.info("Run {}: dispatching {} stages in parallel: {}", run.getId(), dispatchable.size(),
                    dispatchable.stream().map(StageNode::type).toList());
        }

        List<CompletableFuture<StageAttemptOutcome>> futures = dispatchable.stream()
                .map(node -> CompletableFuture.supplyAsync(
                        () -> attemptStage(run.getId(), run.getScenarioTag(), node, snapshot,
                                approvedByStage.get(node.type()), approvedStages,
                                clarificationRounds.get(node.type())),
                        stageExecutor))
                .toList();

        for (int i = 0; i < dispatchable.size(); i++) {
            StageNode node = dispatchable.get(i);
            StageAttemptOutcome outcome;
            try {
                outcome = futures.get(i).join();
            } catch (CompletionException e) {
                // Leave the stage re-dispatchable so that fixing the configuration and calling
                // /advance resumes the run, rather than stranding it mid-dispatch in RUNNING.
                throw resetAndRethrow(run.getId(), byType.get(node.type()), e);
            }
            applyOutcome(run, node, byType.get(node.type()), outcome);
        }
    }

    /**
     * Runs one stage's agent, retrying in place up to the node's retry budget while its exit
     * gate rejects the content. Runs off the scheduling thread and touches no JPA state.
     */
    private StageAttemptOutcome attemptStage(String runId, String scenarioTag, StageNode node, RunView snapshot,
                                              boolean approvalAlreadyGranted, Set<StageType> approvedStages,
                                              int clarificationRound) {
        Agent agent = agentCatalog.forStage(node.type());
        AgentContext context = new AgentContext(runId, scenarioTag, node.type(), snapshot,
                artifactWriter.workspaceFor(runId), artifactWriter.repoRoot());

        List<String> retryReasons = new ArrayList<>();
        int maxAttempts = node.maxRetries() + 1;

        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            AgentOutput output;
            try {
                output = agent.execute(context);
            } catch (LlmCallException e) {
                // A permanent model failure - bad key, retired model - will fail identically on
                // every attempt. Burning the retry budget on it only delays the real message.
                if (!e.isTransient()) {
                    throw e;
                }
                log.warn("Run {} stage {} attempt {} hit a transient model failure: {}", runId,
                        node.type(), attempt, e.getMessage());
                retryReasons.add("attempt " + attempt + " errored: " + e.getMessage());
                continue;
            } catch (RuntimeException e) {
                log.warn("Run {} stage {} attempt {} threw: {}", runId, node.type(), attempt, e.toString());
                retryReasons.add("attempt " + attempt + " errored: " + e.getMessage());
                continue;
            }

            List<PolicyViolation> violations = policyEngine.evaluate(node.type(), output.content());
            RunView withOutput = runStateService.withStageOutput(snapshot, node.type(), StageStatus.RUNNING,
                    output.content(), output.contentHash());
            List<PolicyViolation> gateViolations =
                    gateViolations(node.type(), output.content(), withOutput, approvedStages);

            // Evaluated as if approved, to separate "the content is wrong" (retry) from
            // "the content is fine but a human has not signed it off yet" (block).
            GateResult contentGate = node.exitGate()
                    .evaluate(new GateContext(withOutput, node.type(), true, gateViolations));
            if (!contentGate.passed()) {
                retryReasons.add("attempt " + attempt + " failed exit gate: " + contentGate.reason());
                continue;
            }

            // An agent that says it needs an answer is taken at its word: the stage holds here
            // rather than proceeding on the assumption the agent would otherwise have invented.
            // A question already answered on this run cannot block again - otherwise an agent that
            // restates its questions after being answered would deadlock its own stage.
            Set<String> alreadyAnswered = snapshot.clarifications().stream()
                    .map(AnsweredQuestion::question)
                    .collect(Collectors.toSet());
            List<ClarificationQuestion> questions = clarificationRound >= properties.maxClarificationRounds()
                    ? List.of()
                    : ClarificationParser.parse(output.content()).stream()
                            .filter(q -> !alreadyAnswered.contains(q.question()))
                            .toList();
            if (!questions.isEmpty()) {
                return new StageAttemptOutcome(node.type(), StageAttemptOutcome.Kind.NEEDS_CLARIFICATION,
                        output, violations,
                        questions.size() + " question(s) must be answered before this stage can proceed",
                        attempt, List.copyOf(retryReasons), questions, null);
            }

            // Compile and test the change before a human is asked to look at it. A build failure
            // is a retry reason, so the agent gets the errors and another attempt.
            VerificationResult verification = verifyProducedFiles(node.type(), snapshot, output.content());
            if (verification.isFailure()) {
                retryReasons.add("attempt " + attempt + " failed verification: "
                        + verification.asRetryFeedback());
                continue;
            }

            boolean forcedReview = violations.stream()
                    .anyMatch(v -> v.severity() == PolicyViolation.Severity.HIGH);
            GateResult realGate = node.exitGate()
                    .evaluate(new GateContext(withOutput, node.type(), approvalAlreadyGranted, gateViolations));

            if (realGate.passed() && !forcedReview) {
                return new StageAttemptOutcome(node.type(), StageAttemptOutcome.Kind.PASSED, output, violations,
                        realGate.reason(), attempt, List.copyOf(retryReasons), List.of(), verification);
            }
            String reason = forcedReview
                    ? "high-severity policy violation requires human review before this stage can pass"
                    : realGate.reason();
            return new StageAttemptOutcome(node.type(), StageAttemptOutcome.Kind.NEEDS_APPROVAL, output,
                    violations, reason, attempt, List.copyOf(retryReasons), List.of(), verification);
        }

        return new StageAttemptOutcome(node.type(), StageAttemptOutcome.Kind.FAILED, null, List.of(),
                "exit gate never satisfied after " + maxAttempts + " attempt(s)", maxAttempts,
                List.copyOf(retryReasons), List.of(), null);
    }

    /**
     * Verifies the stages that actually produce files. The TEST stage is verified together with the
     * implementation it tests, since its test classes reference code that is not in the tree yet.
     */
    private VerificationResult verifyProducedFiles(StageType stage, RunView snapshot, String content) {
        if (stage != StageType.IMPLEMENTATION && stage != StageType.TEST) {
            return VerificationResult.skipped("this stage produces no files to build");
        }
        List<ProposedFile> files = new ArrayList<>();
        if (stage == StageType.TEST) {
            files.addAll(ProposedChangeParser.parse(snapshot.contentOf(StageType.IMPLEMENTATION)));
        }
        files.addAll(ProposedChangeParser.parse(content));
        return buildVerifier.verify(stage, artifactWriter.repoRoot(), files);
    }

    // --- outcome application ------------------------------------------------------------

    private void applyOutcome(RunEntity run, StageNode node, StageExecutionEntity execution,
                               StageAttemptOutcome outcome) {
        String runId = run.getId();

        for (String retryReason : outcome.retryReasons()) {
            auditLogger.log(runId, node.type(), AuditEventType.STAGE_RETRIED, retryReason);
        }
        if (outcome.verification() != null) {
            VerificationResult verification = outcome.verification();
            if (verification.status() != VerificationResult.Status.SKIPPED) {
                auditLogger.log(runId, node.type(),
                        verification.status() == VerificationResult.Status.PASSED
                                ? AuditEventType.BUILD_VERIFIED : AuditEventType.BUILD_FAILED,
                        verification.summary());
            }
        }
        for (PolicyViolation violation : outcome.violations()) {
            auditLogger.log(runId, node.type(), AuditEventType.POLICY_VIOLATION,
                    "[" + violation.severity() + "] " + violation.ruleName() + ": " + violation.message());
        }
        for (int i = 0; i < outcome.attempts(); i++) {
            execution.incrementAttemptCount();
        }

        if (outcome.hasOutput()) {
            execution.setOutputContent(outcome.output().content());
            execution.setOutputHash(outcome.output().contentHash());
            artifactWriter.writeStageOutput(runId, node.type(), execution.getRevision(),
                    outcome.output().content());
        }

        switch (outcome.kind()) {
            case PASSED -> {
                stageExecutionRepository.save(execution);
                markPassed(runId, execution, node, "exit gate passed ("
                        + outcome.output().llmMode() + ", attempt " + outcome.attempts() + ")");
            }
            case NEEDS_APPROVAL -> {
                execution.setStatus(StageStatus.BLOCKED_ON_APPROVAL);
                execution.setInputHashSnapshot(currentInputHash(runId, node));
                stageExecutionRepository.save(execution);
                approvalService.request(runId, node.type(), execution.getRevision(),
                        execution.getOutputHash(), outcome.reason());
                run.setStatus(RunStatus.BLOCKED_ON_APPROVAL);
                runRepository.save(run);
            }
            case NEEDS_CLARIFICATION -> {
                execution.setStatus(StageStatus.BLOCKED_ON_CLARIFICATION);
                execution.incrementClarificationRounds();
                execution.setInputHashSnapshot(currentInputHash(runId, node));
                stageExecutionRepository.save(execution);
                clarificationService.raise(runId, node.type(), execution.getRevision(), outcome.questions());
                run.setStatus(RunStatus.BLOCKED_ON_CLARIFICATION);
                runRepository.save(run);
            }
            case ENTRY_GATE_FAILED -> {
                auditLogger.log(runId, node.type(), AuditEventType.STAGE_FAILED,
                        "Entry gate refused dispatch: " + outcome.reason());
                failRun(run, execution, "entry gate failed for " + node.type() + ": " + outcome.reason());
            }
            case FAILED -> {
                auditLogger.log(runId, node.type(), AuditEventType.STAGE_FAILED,
                        "Stage failed: " + outcome.reason());
                replanOrFail(runId, execution, node, outcome.reason());
            }
        }
    }

    /**
     * Describes why this checkpoint was taken, so the commit history reads as the run's story rather
     * than a series of identical "state updated" entries.
     */
    private String checkpointReason(RunEntity run, Map<StageType, StageExecutionEntity> byType) {
        return switch (run.getStatus()) {
            case PASSED -> "run complete, release readiness returned GO";
            case BLOCKED_ON_CLARIFICATION -> "halted for an answer to "
                    + byType.values().stream()
                    .filter(e -> e.getStatus() == StageStatus.BLOCKED_ON_CLARIFICATION)
                    .map(e -> e.getStageType().name())
                    .findFirst().orElse("a question");
            case BLOCKED_ON_APPROVAL -> "halted for sign-off on "
                    + byType.values().stream()
                    .filter(e -> e.getStatus() == StageStatus.BLOCKED_ON_APPROVAL)
                    .map(e -> e.getStageType().name())
                    .findFirst().orElse("a stage");
            case ABORTED -> "run aborted";
            case FAILED -> "run failed";
            case RUNNING -> "progress";
        };
    }

    private void markPassed(String runId, StageExecutionEntity execution, StageNode node, String detail) {
        execution.setStatus(StageStatus.PASSED);
        execution.setCompletedAt(Instant.now());
        execution.setInputHashSnapshot(currentInputHash(runId, node));
        stageExecutionRepository.save(execution);
        auditLogger.log(runId, node.type(), AuditEventType.STAGE_COMPLETED,
                "Stage passed: " + detail, "outputHash=" + execution.getOutputHash()
                        + ", revision=" + execution.getRevision()
                        + ", attempts=" + execution.getAttemptCount(), null);

        // A phase boundary is the natural checkpoint: the unit a reviewer reasons about is
        // "inception is settled", not "the fourth stage finished".
        if (phaseJustCompleted(runId, node.type())) {
            checkpointService.capture(runId, node.type().phase(),
                    node.type().phase().displayName() + " complete - " + node.type().phase().intent());
        }
    }

    /** True when {@code stage} passing was the last outstanding stage of its phase. */
    private boolean phaseJustCompleted(String runId, StageType stage) {
        List<StageExecutionEntity> executions = stageExecutionRepository.findByRunId(runId);
        return executions.stream()
                .filter(execution -> execution.getStageType().phase() == stage.phase())
                .allMatch(execution -> execution.getStatus() == StageStatus.PASSED);
    }

    /**
     * A permanently failed or rejected stage is rolled back (with everything downstream of it)
     * and re-planned, until the revision budget is spent - at which point the run aborts rather
     * than looping.
     */
    private void replanOrFail(String runId, StageExecutionEntity execution, StageNode node, String reason) {
        RunEntity run = runStateService.requireRun(runId);
        if (execution.getRevision() >= properties.maxRevisions()) {
            auditLogger.log(runId, node.type(), AuditEventType.RUN_ABORTED,
                    "Re-plan budget exhausted (revision " + execution.getRevision() + " of "
                            + properties.maxRevisions() + "): " + reason);
            execution.setStatus(StageStatus.FAILED);
            stageExecutionRepository.save(execution);
            run.setStatus(RunStatus.ABORTED);
            run.setCompletedAt(Instant.now());
            runRepository.save(run);
            // Checkpoint here: the next tick returns early on a terminal status, so without this
            // the committed record freezes at whatever the run was doing before it aborted.
            checkpointService.capture(runId, "run aborted: " + reason);
            runReportService.write(runId);
            return;
        }
        rollbackManager.rollbackFrom(runId, node.type(), reason);
        run.setStatus(RunStatus.RUNNING);
        runRepository.save(run);
    }

    private void failRun(RunEntity run, StageExecutionEntity execution, String reason) {
        execution.setStatus(StageStatus.FAILED);
        execution.setCompletedAt(Instant.now());
        stageExecutionRepository.save(execution);
        run.setStatus(RunStatus.FAILED);
        run.setCompletedAt(Instant.now());
        runRepository.save(run);
        auditLogger.log(run.getId(), execution.getStageType(), AuditEventType.RUN_ABORTED, reason);
        checkpointService.capture(run.getId(), "run failed: " + reason);
        runReportService.write(run.getId());
    }

    private RunEntity settle(RunEntity run, Map<StageType, StageExecutionEntity> byType) {
        boolean allPassed = byType.values().stream().allMatch(e -> e.getStatus() == StageStatus.PASSED);
        boolean awaitingApproval = byType.values().stream()
                .anyMatch(e -> e.getStatus() == StageStatus.BLOCKED_ON_APPROVAL);
        boolean awaitingAnswer = byType.values().stream()
                .anyMatch(e -> e.getStatus() == StageStatus.BLOCKED_ON_CLARIFICATION);

        if (allPassed) {
            run.setStatus(RunStatus.PASSED);
            run.setCompletedAt(Instant.now());
            runRepository.save(run);
            auditLogger.log(run.getId(), null, AuditEventType.RUN_COMPLETED,
                    "All stages passed; release readiness returned GO");
        } else if (awaitingAnswer) {
            run.setStatus(RunStatus.BLOCKED_ON_CLARIFICATION);
            runRepository.save(run);
        } else if (awaitingApproval) {
            run.setStatus(RunStatus.BLOCKED_ON_APPROVAL);
            runRepository.save(run);
        } else {
            run.setStatus(RunStatus.FAILED);
            run.setCompletedAt(Instant.now());
            runRepository.save(run);
            auditLogger.log(run.getId(), null, AuditEventType.RUN_ABORTED,
                    "Run cannot progress; no stage is dispatchable. Stage states: "
                            + byType.values().stream()
                            .map(e -> e.getStageType() + "=" + e.getStatus())
                            .sorted()
                            .toList());
        }
        return run;
    }

    // --- helpers ------------------------------------------------------------------------

    /**
     * Puts a stage that died mid-dispatch back to PENDING and rethrows the underlying cause. The run
     * stays resumable: the operator sees the real error, fixes it, and calls /advance.
     */
    private RuntimeException resetAndRethrow(String runId, StageExecutionEntity execution,
                                              CompletionException wrapper) {
        Throwable cause = wrapper.getCause() == null ? wrapper : wrapper.getCause();
        execution.setStatus(StageStatus.PENDING);
        stageExecutionRepository.save(execution);
        auditLogger.log(runId, execution.getStageType(), AuditEventType.STAGE_FAILED,
                "Dispatch aborted, stage re-queued: " + cause.getMessage());
        return cause instanceof RuntimeException runtime
                ? runtime
                : new IllegalStateException(cause.getMessage(), cause);
    }

    /**
     * Violations the stage's exit gate should see. For most stages that is just its own output.
     * RELEASE_READINESS additionally sees every violation still open elsewhere in the run, so a
     * guardrail tripped upstream cannot be released past - unless a human explicitly signed that
     * stage off, which is what accepting the risk means here.
     */
    private List<PolicyViolation> gateViolations(StageType stageType, String content, RunView snapshot,
                                                  Set<StageType> approvedStages) {
        List<PolicyViolation> own = policyEngine.evaluate(stageType, content);
        if (stageType != StageType.RELEASE_READINESS) {
            return own;
        }
        List<PolicyViolation> all = new ArrayList<>(own);
        snapshot.stageOutputs().forEach((stage, view) -> {
            if (stage != stageType && !approvedStages.contains(stage)) {
                all.addAll(policyEngine.evaluate(stage, view.content()));
            }
        });
        return List.copyOf(all);
    }

    private Set<StageType> approvedStages(String runId) {
        return stageExecutionRepository.findByRunId(runId).stream()
                .filter(e -> approvalService.isGranted(runId, e.getStageType(), e.getRevision()))
                .map(StageExecutionEntity::getStageType)
                .collect(Collectors.toCollection(() -> EnumSet.noneOf(StageType.class)));
    }

    private String currentInputHash(String runId, StageNode node) {
        return replanService.hashUpstreamOutputs(node, index(stageExecutionRepository.findByRunId(runId)));
    }

    private StageExecutionEntity requireExecution(String runId, StageType stageType) {
        return stageExecutionRepository.findByRunIdAndStageType(runId, stageType)
                .orElseThrow(() -> new IllegalStateException(
                        "Run " + runId + " has no execution record for stage " + stageType));
    }

    private static Map<StageType, StageExecutionEntity> index(List<StageExecutionEntity> executions) {
        Map<StageType, StageExecutionEntity> byType = new EnumMap<>(StageType.class);
        executions.forEach(e -> byType.put(e.getStageType(), e));
        return byType;
    }

    private static boolean isTerminal(RunStatus status) {
        return status == RunStatus.PASSED || status == RunStatus.FAILED || status == RunStatus.ABORTED;
    }
}
