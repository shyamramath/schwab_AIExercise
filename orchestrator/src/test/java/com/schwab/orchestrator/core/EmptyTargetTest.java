package com.schwab.orchestrator.core;

import com.schwab.orchestrator.clarification.ClarificationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The orchestrator must work against a target system that does not exist yet - that is the whole
 * premise of building one with it. Here the repository root is an empty directory: no source tree,
 * no focus files, nothing to summarize.
 *
 * <p>This is what has to hold before the hand-written urlshortener module can be deleted and
 * rebuilt through the pipeline. If the engine needed the target to be there, it could never create
 * one.
 */
@SpringBootTest
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:empty-target;DB_CLOSE_DELAY=-1")
class EmptyTargetTest {

    @TempDir
    static Path emptyRepo;

    @DynamicPropertySource
    static void emptyTarget(DynamicPropertyRegistry registry) throws IOException {
        // A bare module skeleton: the build file and empty source roots, which is the seed state a
        // from-scratch build starts from. The orchestrator cannot write build files by design.
        Files.createDirectories(emptyRepo.resolve("app/src/main/java"));
        Files.createDirectories(emptyRepo.resolve("app/src/test/java"));
        Files.writeString(emptyRepo.resolve("app/pom.xml"), "<project/>\n");
        registry.add("orchestrator.repo-root", () -> emptyRepo.toAbsolutePath().toString());
        registry.add("orchestrator.source-root", () -> "app/src/main/java");
        registry.add("orchestrator.base-package-path", () -> "com/example/app");
    }

    @Autowired
    private OrchestrationEngine engine;

    @Autowired
    private StageExecutionRepository stageExecutionRepository;

    @Autowired
    private ClarificationService clarificationService;

    @Test
    void aRunStartsAndReachesTheDesignGateWithNoExistingCode() {
        RunEntity run = engine.startRun("greenfield",
                "Create a service that turns a long URL into a short code and resolves it back.");

        assertThat(run.getStatus()).isEqualTo(RunStatus.BLOCKED_ON_APPROVAL);
        assertThat(execution(run.getId(), StageType.REQUIREMENTS).getStatus())
                .isEqualTo(StageStatus.PASSED);
        assertThat(execution(run.getId(), StageType.ARCHITECTURE).getStatus())
                .isEqualTo(StageStatus.BLOCKED_ON_APPROVAL);
    }

    @Test
    void aRunCompletesEndToEndAgainstAnEmptyTarget() {
        RunEntity run = engine.startRun("greenfield", "Create the short-link creation endpoint.");
        engine.recordApproval(run.getId(), StageType.ARCHITECTURE, true, "staff-engineer", "ok");
        RunEntity completed = engine.recordApproval(run.getId(), StageType.IMPLEMENTATION, true,
                "tech-lead", "ok");

        assertThat(completed.getStatus()).isEqualTo(RunStatus.PASSED);
        assertThat(stageExecutionRepository.findByRunId(run.getId()))
                .allSatisfy(stage -> assertThat(stage.getStatus()).isEqualTo(StageStatus.PASSED));
    }

    @Test
    void theClarificationLoopStillWorksWithNoCodebaseToReasoneAbout() {
        RunEntity run = engine.startRun("ambiguous", "Links should expire, somehow.");

        assertThat(run.getStatus()).isEqualTo(RunStatus.BLOCKED_ON_CLARIFICATION);
        assertThat(clarificationService.openFor(run.getId())).isNotEmpty();
    }

    @Test
    void theMissingSourceTreeIsReportedToTheAgentRatherThanFailingTheRun() {
        RunEntity run = engine.startRun("brownfield", "Extend the analytics that do not exist yet.");

        // A brownfield request against an empty tree is odd but must not crash: the design agent is
        // told the tree is empty and proceeds, rather than the stage erroring out.
        assertThat(run.getStatus()).isIn(RunStatus.BLOCKED_ON_APPROVAL, RunStatus.BLOCKED_ON_CLARIFICATION);
        assertThat(execution(run.getId(), StageType.REQUIREMENTS).getStatus())
                .isEqualTo(StageStatus.PASSED);
    }

    private StageExecutionEntity execution(String runId, StageType stageType) {
        return stageExecutionRepository.findByRunIdAndStageType(runId, stageType).orElseThrow();
    }
}
