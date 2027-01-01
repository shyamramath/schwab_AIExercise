package com.schwab.orchestrator.report;

import com.schwab.orchestrator.checkpoint.CheckpointService;
import com.schwab.orchestrator.checkpoint.RunSnapshot;
import com.schwab.orchestrator.config.OrchestratorProperties;
import com.schwab.orchestrator.core.Phase;
import com.schwab.orchestrator.core.RunNotFoundException;
import com.schwab.orchestrator.core.StageType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Renders a run as a readable report, phase by phase.
 *
 * <p>The checkpoints already hold everything that happened, but JSON is a record, not an account.
 * This is the account: what was asked, what each phase decided, which questions a human answered,
 * what they approved and against which content, what was verified, and what was produced - in the
 * order it happened.
 *
 * <p>Derived entirely from the committed snapshot, so the report cannot claim anything the audit
 * trail does not support.
 */
@Service
public class RunReportService {

    private static final Logger log = LoggerFactory.getLogger(RunReportService.class);

    private final CheckpointService checkpointService;
    private final OrchestratorProperties properties;

    public RunReportService(CheckpointService checkpointService, OrchestratorProperties properties) {
        this.checkpointService = checkpointService;
        this.properties = properties;
    }

    public String render(String runId) {
        RunSnapshot snapshot = snapshotFor(runId);
        StringBuilder md = new StringBuilder();

        header(md, snapshot);
        summary(md, snapshot);
        for (Phase phase : Phase.values()) {
            phaseSection(md, snapshot, phase);
        }
        humanDecisions(md, snapshot);
        artifacts(md, snapshot);
        timeline(md, snapshot);

        return md.toString();
    }

    /**
     * Live state when the run is still in the database, otherwise the committed snapshot. A report
     * has to remain renderable after the database is gone, or "the committed state is the portable
     * record" is a claim nothing can honour.
     */
    private RunSnapshot snapshotFor(String runId) {
        try {
            return checkpointService.snapshot(runId);
        } catch (RunNotFoundException notLive) {
            return checkpointService.readCommitted(runId)
                    .orElseThrow(() -> notLive);
        }
    }

    /** Writes the report next to the run's state. Best-effort: a report is a view, not the record. */
    public Optional<Path> write(String runId) {
        try {
            Path file = Path.of(properties.workspaceRoot()).resolve(runId).resolve("report.md")
                    .toAbsolutePath();
            Files.createDirectories(file.getParent());
            Files.writeString(file, render(runId));
            return Optional.of(file);
        } catch (IOException e) {
            log.warn("Could not write the report for run {}: {}", runId, e.getMessage());
            return Optional.empty();
        }
    }

    // --- sections -----------------------------------------------------------------------

    private void header(StringBuilder md, RunSnapshot s) {
        md.append("# Run report: ").append(s.runId()).append("\n\n");
        md.append("| | |\n| --- | --- |\n");
        md.append("| Status | **").append(s.status()).append("** |\n");
        md.append("| Phase reached | ").append(s.phase().displayName()).append(" |\n");
        md.append("| Scenario | `").append(s.scenarioTag()).append("` |\n");
        md.append("| Started | ").append(s.runCreatedAt()).append(" |\n");
        if (s.runCompletedAt() != null) {
            md.append("| Completed | ").append(s.runCompletedAt()).append(" |\n");
            md.append("| Elapsed | ")
                    .append(humanDuration(Duration.between(s.runCreatedAt(), s.runCompletedAt())))
                    .append(" |\n");
        }
        modelUsed(s).ifPresent(mode -> md.append("| Agents backed by | ").append(mode).append(" |\n"));
        md.append("\n## The request\n\n> ").append(s.featureRequest().replace("\n", "\n> ")).append("\n\n");
    }

    private void summary(StringBuilder md, RunSnapshot s) {
        md.append("## Summary by phase\n\n");
        md.append("| Phase | Intent | Stages | Outcome |\n| --- | --- | --- | --- |\n");
        for (Phase phase : Phase.values()) {
            List<RunSnapshot.StageSnapshot> stages = stagesIn(s, phase);
            boolean complete = !stages.isEmpty()
                    && stages.stream().allMatch(stage -> "PASSED".equals(stage.status()));
            String outcome = stages.isEmpty() ? "not reached"
                    : complete ? "complete"
                    : stages.stream().map(RunSnapshot.StageSnapshot::status)
                            .filter(status -> !"PASSED".equals(status))
                            .findFirst().orElse("in progress");
            md.append("| **").append(phase.displayName()).append("** | ").append(phase.intent())
                    .append(" | ").append(stages.size()).append(" | ").append(outcome).append(" |\n");
        }
        md.append("\n");
    }

    private void phaseSection(StringBuilder md, RunSnapshot s, Phase phase) {
        List<RunSnapshot.StageSnapshot> stages = stagesIn(s, phase);
        if (stages.isEmpty()) {
            return;
        }
        md.append("## ").append(phase.displayName()).append("\n\n");
        md.append("*").append(phase.intent()).append("*\n\n");

        for (RunSnapshot.StageSnapshot stage : stages) {
            md.append("### ").append(stage.stage()).append(" — ").append(stage.status());
            if (stage.revision() > 0) {
                md.append(" (revision ").append(stage.revision()).append(")");
            }
            md.append("\n\n");

            md.append("- Agent attempts: ").append(stage.attemptCount());
            if (stage.attemptCount() > 1) {
                md.append(" (retried)");
            }
            md.append("\n");
            if (stage.clarificationRounds() > 0) {
                md.append("- Stopped to ask a human: ").append(stage.clarificationRounds())
                        .append(" time(s)\n");
            }
            if (stage.startedAt() != null && stage.completedAt() != null) {
                md.append("- Took: ")
                        .append(humanDuration(Duration.between(stage.startedAt(), stage.completedAt())))
                        .append("\n");
            }
            if (stage.outputHash() != null) {
                md.append("- Output hash: `").append(stage.outputHash(), 0,
                        Math.min(16, stage.outputHash().length())).append("…`\n");
            }
            verificationFor(s, stage.stage())
                    .ifPresent(verdict -> md.append("- Verification: ").append(verdict).append("\n"));
            approvalFor(s, stage.stage()).ifPresent(approval -> md.append("- Sign-off: **")
                    .append(approval.decision()).append("** by ").append(approval.approver())
                    .append("\n"));
            if (!stage.producedFiles().isEmpty()) {
                md.append("- Produced ").append(stage.producedFiles().size()).append(" file(s)\n");
            }
            md.append("\n");
        }
    }

    private void humanDecisions(StringBuilder md, RunSnapshot s) {
        md.append("## What a human decided\n\n");
        if (s.clarifications().isEmpty() && s.approvals().isEmpty()) {
            md.append("Nothing: this run needed no human input.\n\n");
            return;
        }

        if (!s.clarifications().isEmpty()) {
            md.append("### Questions the agents could not answer themselves\n\n");
            for (RunSnapshot.ClarificationSnapshot q : s.clarifications()) {
                md.append("**").append(q.askedBy()).append(" asked:** ").append(q.question()).append("\n\n");
                if (q.whyItMatters() != null && !q.whyItMatters().isBlank()) {
                    md.append("*Why it mattered:* ").append(q.whyItMatters()).append("\n\n");
                }
                md.append(q.answer() == null
                        ? "*Unanswered.*\n\n"
                        : "**" + q.answeredBy() + " answered:** " + q.answer() + "\n\n");
            }
        }

        if (!s.approvals().isEmpty()) {
            md.append("### Sign-offs\n\n");
            md.append("| Stage | Revision | Decision | Approver | On content | Comment |\n");
            md.append("| --- | --- | --- | --- | --- | --- |\n");
            for (RunSnapshot.ApprovalSnapshot a : s.approvals()) {
                String hash = a.approvedOutputHash() == null ? "—"
                        : "`" + a.approvedOutputHash().substring(0, Math.min(12,
                        a.approvedOutputHash().length())) + "…`";
                md.append("| ").append(a.stage()).append(" | ").append(a.stageRevision())
                        .append(" | **").append(a.decision()).append("** | ").append(a.approver())
                        .append(" | ").append(hash).append(" | ")
                        .append(a.comment() == null ? "" : a.comment().replace("|", "\\|").replace("\n", " "))
                        .append(" |\n");
            }
            md.append("\n");
        }
    }

    private void artifacts(StringBuilder md, RunSnapshot s) {
        List<RunSnapshot.StageSnapshot> producing = s.stages().stream()
                .filter(stage -> !stage.producedFiles().isEmpty())
                .toList();
        if (producing.isEmpty()) {
            return;
        }
        md.append("## Files produced\n\n");
        for (RunSnapshot.StageSnapshot stage : producing) {
            md.append("**").append(stage.stage()).append("** — ")
                    .append(stage.producedFiles().size()).append(" file(s):\n\n");
            stage.producedFiles().forEach(file -> md.append("- `").append(file).append("`\n"));
            md.append("\n");
        }
        md.append("These were written to the repository only if `POST /api/runs/")
                .append(s.runId()).append("/apply` was called; a completed run never applies itself.\n\n");
    }

    private void timeline(StringBuilder md, RunSnapshot s) {
        md.append("## Timeline\n\n");
        md.append("Every state transition, in order. This is the audit trail, not a summary of it.\n\n");
        md.append("| # | Event | Stage | Detail |\n| --- | --- | --- | --- |\n");
        int index = 1;
        for (RunSnapshot.EventSnapshot e : s.auditTrail()) {
            String message = e.message() == null ? "" : e.message().replace("|", "\\|").replace("\n", " ");
            if (message.length() > 160) {
                message = message.substring(0, 157) + "…";
            }
            md.append("| ").append(index++).append(" | `").append(e.eventType()).append("` | ")
                    .append(e.stage() == null ? "—" : e.stage()).append(" | ").append(message)
                    .append(" |\n");
        }
        md.append("\n");
    }

    // --- helpers ------------------------------------------------------------------------

    private List<RunSnapshot.StageSnapshot> stagesIn(RunSnapshot s, Phase phase) {
        return s.stages().stream()
                .filter(stage -> stage.phase() == phase)
                .filter(stage -> !"PENDING".equals(stage.status()))
                .toList();
    }

    private Optional<String> modelUsed(RunSnapshot s) {
        return s.auditTrail().stream()
                .filter(e -> "LLM_MODE_SELECTED".equals(e.eventType()))
                .map(RunSnapshot.EventSnapshot::message)
                .findFirst();
    }

    private Optional<String> verificationFor(RunSnapshot s, StageType stage) {
        return s.auditTrail().stream()
                .filter(e -> e.stage() == stage)
                .filter(e -> "BUILD_VERIFIED".equals(e.eventType()) || "BUILD_FAILED".equals(e.eventType()))
                .map(e -> ("BUILD_VERIFIED".equals(e.eventType()) ? "passed — " : "failed — ") + e.message())
                .reduce((first, second) -> second);
    }

    private Optional<RunSnapshot.ApprovalSnapshot> approvalFor(RunSnapshot s, StageType stage) {
        return s.approvals().stream()
                .filter(a -> a.stage() == stage)
                .reduce((first, second) -> second);
    }

    private static String humanDuration(Duration duration) {
        long seconds = Math.max(0, duration.toSeconds());
        return seconds < 60 ? seconds + "s" : (seconds / 60) + "m " + (seconds % 60) + "s";
    }

    /** Guards against a snapshot whose timestamps have not been set yet. */
    @SuppressWarnings("unused")
    private static Instant orNow(Instant instant) {
        return instant == null ? Instant.now() : instant;
    }
}
