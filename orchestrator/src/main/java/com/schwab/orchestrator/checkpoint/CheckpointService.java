package com.schwab.orchestrator.checkpoint;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.schwab.orchestrator.approval.ApprovalService;
import com.schwab.orchestrator.audit.AuditEventRepository;
import com.schwab.orchestrator.clarification.ClarificationService;
import com.schwab.orchestrator.config.OrchestratorProperties;
import com.schwab.orchestrator.core.Phase;
import com.schwab.orchestrator.core.RunEntity;
import com.schwab.orchestrator.core.RunStateService;
import com.schwab.orchestrator.core.StageExecutionEntity;
import com.schwab.orchestrator.core.StageExecutionRepository;
import com.schwab.orchestrator.core.StageStatus;
import com.schwab.orchestrator.workspace.ProposedChangeParser;
import com.schwab.orchestrator.workspace.ProposedFile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Writes a run's state to disk as JSON and commits it, at every phase boundary and whenever the run
 * stops for a human.
 *
 * <p>Two things motivate this over relying on the database. A checkpoint is reviewable - the
 * questions asked, the answers given, who approved what and against which content hash, all land in
 * the repository next to the code the run produced. And it is portable: the database is this
 * machine's working state, while the committed snapshot is what survives being moved, inspected
 * months later, or handed to someone auditing the change.
 */
@Service
public class CheckpointService {

    private static final Logger log = LoggerFactory.getLogger(CheckpointService.class);

    private final RunStateService runStateService;
    private final StageExecutionRepository stageExecutionRepository;
    private final ClarificationService clarificationService;
    private final ApprovalService approvalService;
    private final AuditEventRepository auditEventRepository;
    private final GitCheckpointCommitter committer;
    private final OrchestratorProperties properties;
    private final ObjectMapper objectMapper;

    public CheckpointService(RunStateService runStateService,
                              StageExecutionRepository stageExecutionRepository,
                              ClarificationService clarificationService, ApprovalService approvalService,
                              AuditEventRepository auditEventRepository, GitCheckpointCommitter committer,
                              OrchestratorProperties properties) {
        this.runStateService = runStateService;
        this.stageExecutionRepository = stageExecutionRepository;
        this.clarificationService = clarificationService;
        this.approvalService = approvalService;
        this.auditEventRepository = auditEventRepository;
        this.committer = committer;
        this.properties = properties;
        this.objectMapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                .enable(SerializationFeature.INDENT_OUTPUT);
    }

    /**
     * Captures the run and commits it. Named for what the checkpoint represents - a phase completing,
     * a run halting for an answer - so the commit history reads as the run's story.
     *
     * @return the written snapshot path, or empty if checkpointing is off or failed
     */
    public Optional<Path> capture(String runId, String reason) {
        return capture(runId, null, reason);
    }

    /**
     * @param attributedPhase the phase this checkpoint records, or null to use the run's current
     *                        phase. A phase-completion checkpoint must be attributed to the phase
     *                        that completed, not the one the run has already moved into - otherwise
     *                        {@code inception.json} never records inception finishing, because by
     *                        the time the last inception stage passes the current phase is already
     *                        construction.
     */
    public Optional<Path> capture(String runId, Phase attributedPhase, String reason) {
        if (!properties.checkpointEnabled()) {
            return Optional.empty();
        }
        try {
            RunSnapshot snapshot = snapshot(runId, attributedPhase);
            Path file = write(runId, snapshot);
            committer.commit(runId, file, reason, snapshot.phase());
            return Optional.of(file);
        } catch (IOException e) {
            // A checkpoint is a record of work already done; failing to write one must not undo it.
            log.warn("Could not checkpoint run {}: {}", runId, e.getMessage());
            return Optional.empty();
        }
    }

    public RunSnapshot snapshot(String runId) {
        return snapshot(runId, null);
    }

    /**
     * Reads a run's committed snapshot from disk. This is what makes the committed state actually
     * portable: a run whose database rows are gone - a fresh machine, a wiped working directory,
     * an audit months later - is still fully readable from the repository.
     */
    public Optional<RunSnapshot> readCommitted(String runId) {
        Path file = snapshotPathFor(runId).resolve("current.json");
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        try {
            return Optional.of(objectMapper.readValue(Files.readString(file), RunSnapshot.class));
        } catch (IOException e) {
            log.warn("Could not read the committed snapshot for run {}: {}", runId, e.getMessage());
            return Optional.empty();
        }
    }

    public RunSnapshot snapshot(String runId, Phase attributedPhase) {
        RunEntity run = runStateService.requireRun(runId);
        List<StageExecutionEntity> executions = stageExecutionRepository.findByRunId(runId);
        Phase phase = attributedPhase != null ? attributedPhase : currentPhase(executions);

        List<RunSnapshot.StageSnapshot> stages = executions.stream()
                .sorted(Comparator.comparing(StageExecutionEntity::getStageType))
                .map(execution -> new RunSnapshot.StageSnapshot(
                        execution.getStageType(),
                        execution.getStageType().phase(),
                        execution.getStatus().name(),
                        execution.getAttemptCount(),
                        execution.getRevision(),
                        execution.getClarificationRounds(),
                        execution.getOutputHash(),
                        execution.getInputHashSnapshot(),
                        execution.getStartedAt(),
                        execution.getCompletedAt(),
                        ProposedChangeParser.parse(execution.getOutputContent()).stream()
                                .map(ProposedFile::path)
                                .toList()))
                .toList();

        List<RunSnapshot.ClarificationSnapshot> clarifications = clarificationService.forRun(runId).stream()
                .map(c -> new RunSnapshot.ClarificationSnapshot(c.getStageType(), c.getStageRevision(),
                        c.getQuestion(), c.getWhyItMatters(), c.getAnswer(), c.getAnsweredBy(),
                        c.getRaisedAt(), c.getAnsweredAt()))
                .toList();

        List<RunSnapshot.ApprovalSnapshot> approvals = approvalService.forRun(runId).stream()
                .map(a -> new RunSnapshot.ApprovalSnapshot(a.getStageType(), a.getStageRevision(),
                        a.getDecision().name(), a.getApprover(), a.getComment(), a.getApprovedOutputHash(),
                        a.getRequestedAt(), a.getDecidedAt()))
                .toList();

        List<RunSnapshot.EventSnapshot> auditTrail =
                auditEventRepository.findByRunIdOrderByTimestampAsc(runId).stream()
                        .map(e -> new RunSnapshot.EventSnapshot(e.getId(), e.getTimestamp(),
                                e.getStageType(), e.getEventType().name(), e.getMessage(),
                                e.getCausedByEventId()))
                        .toList();

        return new RunSnapshot(run.getId(), run.getScenarioTag(), run.getFeatureRequest(), run.getStatus(),
                phase, phase.intent(), Instant.now(), run.getCreatedAt(), run.getCompletedAt(),
                stages, clarifications, approvals, auditTrail);
    }

    /**
     * The phase the run is working in: the earliest phase that is not finished. A run whose
     * inception stages have all passed is in construction, even if nothing there has started yet.
     */
    public Phase currentPhase(List<StageExecutionEntity> executions) {
        for (Phase phase : Phase.values()) {
            boolean complete = executions.stream()
                    .filter(execution -> execution.getStageType().phase() == phase)
                    .allMatch(execution -> execution.getStatus() == StageStatus.PASSED);
            if (!complete) {
                return phase;
            }
        }
        return Phase.VALIDATION;
    }

    public Path snapshotPathFor(String runId) {
        return Path.of(properties.workspaceRoot()).resolve(runId).resolve("state").toAbsolutePath();
    }

    private Path write(String runId, RunSnapshot snapshot) throws IOException {
        Path directory = snapshotPathFor(runId);
        Files.createDirectories(directory);

        // One file per phase, overwritten as that phase progresses, plus the latest overall. The
        // per-phase files make the commit history show which phase each checkpoint belongs to.
        Path phaseFile = directory.resolve(snapshot.phase().name().toLowerCase() + ".json");
        String json = objectMapper.writeValueAsString(snapshot);
        Files.writeString(phaseFile, json);
        Files.writeString(directory.resolve("current.json"), json);
        return phaseFile;
    }
}
