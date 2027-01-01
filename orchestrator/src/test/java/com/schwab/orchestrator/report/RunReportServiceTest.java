package com.schwab.orchestrator.report;

import com.schwab.orchestrator.checkpoint.CheckpointService;
import com.schwab.orchestrator.core.OrchestrationEngine;
import com.schwab.orchestrator.core.RunEntity;
import com.schwab.orchestrator.core.RunNotFoundException;
import com.schwab.orchestrator.core.RunRepository;
import com.schwab.orchestrator.core.RunStateService;
import com.schwab.orchestrator.core.RunStatus;
import com.schwab.orchestrator.core.StageType;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A report is the account a reviewer or auditor reads instead of the JSON, so these assert it says
 * what actually happened - including that it stays renderable once the database is gone, which is
 * the only thing that makes "the committed snapshot is the portable record" true.
 */
@SpringBootTest
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:report-test;DB_CLOSE_DELAY=-1",
        "orchestrator.workspace-root=target/test-reports"
})
class RunReportServiceTest {

    @Autowired
    private OrchestrationEngine engine;

    @Autowired
    private RunReportService reportService;

    @Autowired
    private CheckpointService checkpointService;

    @Autowired
    private RunRepository runRepository;

    @Autowired
    private RunStateService runStateService;

    @Test
    void theReportAccountsForEveryPhaseTheRunReached() {
        String runId = driveToCompletion();

        String report = reportService.render(runId);

        assertThat(report)
                .contains("# Run report: " + runId)
                .contains("| Status | **PASSED** |")
                .contains("## Inception")
                .contains("## Construction")
                .contains("## Validation")
                // the phase intents, so a reader knows what each phase was for
                .contains("Intent is clarified and a design is agreed")
                .contains("The change is implemented, tested, and documented");
    }

    @Test
    void theReportNamesWhoApprovedWhatAndAgainstWhichContent() {
        String runId = driveToCompletion();

        String report = reportService.render(runId);

        assertThat(report)
                .contains("## What a human decided")
                .contains("### Sign-offs")
                .contains("staff-engineer")
                .contains("GRANTED");
        // An approval is only auditable if the report ties it to the content that was signed.
        assertThat(report).contains("On content");
    }

    @Test
    void theReportRecordsVerificationAndProducedFiles() {
        String runId = driveToCompletion();

        String report = reportService.render(runId);

        assertThat(report).contains("## Files produced");
        // And is explicit that producing files is not the same as applying them.
        assertThat(report).contains("never applies itself");
    }

    @Test
    void theReportCarriesTheFullTimelineRatherThanASummary() {
        String runId = driveToCompletion();

        String report = reportService.render(runId);

        assertThat(report)
                .contains("## Timeline")
                .contains("`RUN_STARTED`")
                .contains("`RUN_COMPLETED`")
                .contains("`APPROVAL_GRANTED`");
    }

    @Test
    void theReportIsWrittenBesideTheRunState() {
        String runId = driveToCompletion();

        assertThat(reportService.write(runId))
                .get()
                .satisfies(path -> assertThat(path).exists().hasFileName("report.md"));
    }

    @Test
    void aRunIsStillReportableOnceItsDatabaseRowsAreGone() {
        String runId = driveToCompletion();
        assertThat(checkpointService.readCommitted(runId)).isPresent();

        // Delete the run from the database, leaving only the committed snapshot on disk. This is
        // the case the portability claim rests on: a fresh machine, a wiped workspace, an audit
        // months later - the repository alone must still account for the run.
        runRepository.deleteById(runId);
        assertThatThrownBy(() -> runStateService.requireRun(runId))
                .isInstanceOf(RunNotFoundException.class);

        String fromCommitted = reportService.render(runId);

        assertThat(fromCommitted)
                .contains("# Run report: " + runId)
                .contains("| Status | **PASSED** |")
                .contains("## Inception")
                .contains("## Construction")
                .contains("### Sign-offs")
                .contains("staff-engineer");
    }

    @Test
    void anUnknownRunWithNoCommittedStateIsStillANotFound() {
        assertThatThrownBy(() -> reportService.render("run-never-existed"))
                .isInstanceOf(RunNotFoundException.class);
    }

    private String driveToCompletion() {
        RunEntity run = engine.startRun("greenfield", "Add a link status endpoint.");
        engine.recordApproval(run.getId(), StageType.ARCHITECTURE, true, "staff-engineer", "design ok");
        RunEntity completed = engine.recordApproval(run.getId(), StageType.IMPLEMENTATION, true,
                "tech-lead", "code ok");
        assertThat(completed.getStatus()).isEqualTo(RunStatus.PASSED);
        return run.getId();
    }
}
