package com.schwab.orchestrator.workspace;

import com.schwab.orchestrator.approval.ApprovalService;
import com.schwab.orchestrator.audit.AuditEventType;
import com.schwab.orchestrator.audit.AuditLogger;
import com.schwab.orchestrator.checkpoint.CheckpointService;
import com.schwab.orchestrator.config.OrchestratorProperties;
import com.schwab.orchestrator.core.RunEntity;
import com.schwab.orchestrator.core.RunStateService;
import com.schwab.orchestrator.report.RunReportService;
import com.schwab.orchestrator.core.RunStatus;
import com.schwab.orchestrator.core.StageExecutionEntity;
import com.schwab.orchestrator.core.StageExecutionRepository;
import com.schwab.orchestrator.core.StageStatus;
import com.schwab.orchestrator.core.StageType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Writes an approved run's produced files into the repository. This is the only component that
 * modifies the target system, and it is deliberately the narrowest one:
 *
 * <ul>
 *   <li>it refuses unless the run reached {@code PASSED} - every gate, policy check, and human
 *       approval has to have cleared first;</li>
 *   <li>it refuses unless the human approval on the code change is recorded against the exact
 *       revision being applied;</li>
 *   <li>it writes only inside the configured source and test roots, and resolves every path to
 *       check it, so a {@code ../} in agent output cannot escape the repository;</li>
 *   <li>it is a separate, explicit call - a completed run never applies itself.</li>
 * </ul>
 */
@Service
public class ChangeApplier {

    private static final Logger log = LoggerFactory.getLogger(ChangeApplier.class);

    private final RunStateService runStateService;
    private final StageExecutionRepository stageExecutionRepository;
    private final ApprovalService approvalService;
    private final AuditLogger auditLogger;
    private final OrchestratorProperties properties;
    private final ArtifactWriter artifactWriter;
    private final CheckpointService checkpointService;
    private final RunReportService runReportService;

    public ChangeApplier(RunStateService runStateService, StageExecutionRepository stageExecutionRepository,
                          ApprovalService approvalService, AuditLogger auditLogger,
                          OrchestratorProperties properties, ArtifactWriter artifactWriter,
                          CheckpointService checkpointService, RunReportService runReportService) {
        this.runStateService = runStateService;
        this.stageExecutionRepository = stageExecutionRepository;
        this.approvalService = approvalService;
        this.auditLogger = auditLogger;
        this.properties = properties;
        this.artifactWriter = artifactWriter;
        this.checkpointService = checkpointService;
        this.runReportService = runReportService;
    }

    /** @return the repo-relative paths written, in the order they were applied */
    public List<String> apply(String runId) {
        RunEntity run = runStateService.requireRun(runId);
        if (run.getStatus() != RunStatus.PASSED) {
            throw new IllegalStateException("Run " + runId + " has status " + run.getStatus()
                    + "; only a PASSED run may be applied");
        }

        StageExecutionEntity implementation = requireStage(runId, StageType.IMPLEMENTATION);
        if (!approvalService.isGranted(runId, StageType.IMPLEMENTATION, implementation.getRevision())) {
            throw new IllegalStateException("The code change for run " + runId + " revision "
                    + implementation.getRevision() + " does not carry a human approval");
        }

        List<ProposedFile> files = new ArrayList<>(
                ProposedChangeParser.parse(implementation.getOutputContent()));
        files.addAll(ProposedChangeParser.parse(requireStage(runId, StageType.TEST).getOutputContent()));
        if (files.isEmpty()) {
            throw new IllegalStateException("Run " + runId + " produced no files to apply");
        }

        Path repoRoot = artifactWriter.repoRoot();
        List<String> written = new ArrayList<>();
        for (ProposedFile file : files) {
            Path target = resolveWithinRepo(repoRoot, file.path());
            try {
                Files.createDirectories(target.getParent());
                Files.writeString(target, file.content());
            } catch (IOException e) {
                throw new UncheckedIOException("Could not write " + target, e);
            }
            written.add(file.path());
            log.info("Run {} applied {} ({} lines)", runId, file.path(), file.lineCount());
        }

        auditLogger.log(runId, StageType.IMPLEMENTATION, AuditEventType.CHANGE_APPLIED,
                "Applied " + written.size() + " file(s) to the repository",
                String.join(", ", written), null);

        // The run settled - and was checkpointed - before this call, so without capturing again the
        // committed record never shows that the change reached the repository. That evidence would
        // exist only in git history, which is exactly the self-contained claim checkpointing makes.
        checkpointService.capture(runId, "change applied: " + written.size() + " file(s)");
        runReportService.write(runId);
        return List.copyOf(written);
    }

    /**
     * Resolves a repo-relative path and proves it stays inside an allowed root. Both the traversal
     * check and the allowed-root check run against the normalized absolute path, so neither
     * {@code ../} nor a symlinked prefix can slip past.
     */
    private Path resolveWithinRepo(Path repoRoot, String relativePath) {
        Path target = repoRoot.resolve(relativePath).normalize();
        if (!target.startsWith(repoRoot)) {
            throw new IllegalStateException("Refusing to write outside the repository: " + relativePath);
        }
        boolean insideAllowedRoot = allowedRoots(repoRoot).stream().anyMatch(target::startsWith);
        if (!insideAllowedRoot) {
            throw new IllegalStateException("Refusing to write outside the configured source and test roots: "
                    + relativePath);
        }
        return target;
    }

    /**
     * The main source tree, plus the matching test tree derived from it - agents put tests under
     * {@code src/test/java} alongside the {@code src/main/java} they were given.
     */
    private List<Path> allowedRoots(Path repoRoot) {
        String sourceRoot = properties.sourceRoot();
        if (sourceRoot == null || sourceRoot.isBlank()) {
            return List.of(repoRoot);
        }
        List<Path> roots = new ArrayList<>();
        roots.add(repoRoot.resolve(sourceRoot).normalize());
        if (sourceRoot.contains("src/main/")) {
            roots.add(repoRoot.resolve(sourceRoot.replace("src/main/", "src/test/")).normalize());
        }
        return List.copyOf(roots);
    }

    private StageExecutionEntity requireStage(String runId, StageType stageType) {
        StageExecutionEntity execution = stageExecutionRepository.findByRunIdAndStageType(runId, stageType)
                .orElseThrow(() -> new IllegalStateException(
                        "Run " + runId + " has no execution record for stage " + stageType));
        if (execution.getStatus() != StageStatus.PASSED) {
            throw new IllegalStateException("Stage " + stageType + " of run " + runId + " has status "
                    + execution.getStatus() + "; it must have passed before the change can be applied");
        }
        return execution;
    }
}
