package com.schwab.orchestrator.workspace;

import com.schwab.orchestrator.audit.AuditEventRepository;
import com.schwab.orchestrator.audit.AuditEventType;
import com.schwab.orchestrator.core.OrchestrationEngine;
import com.schwab.orchestrator.core.RunEntity;
import com.schwab.orchestrator.core.RunStatus;
import com.schwab.orchestrator.core.StageType;
import com.schwab.orchestrator.llm.LlmClient;
import com.schwab.orchestrator.llm.ScriptedLlmClient;
import com.schwab.orchestrator.llm.TemplateLlmClient;
import com.schwab.orchestrator.prompt.PromptLibrary;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The applier is the only component that writes to the target system, so these cover both that it
 * does write what was approved, and that it refuses everything else. The repository root is a
 * temporary directory - these tests must never touch the real source tree.
 */
@SpringBootTest
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:apply-test;DB_CLOSE_DELAY=-1",
        "spring.main.allow-bean-definition-overriding=true",
        "orchestrator.workspace-root=target/test-apply"
})
class ChangeApplierTest {

    @TempDir
    static Path tempRepo;

    @DynamicPropertySource
    static void repoRoot(DynamicPropertyRegistry registry) {
        registry.add("orchestrator.repo-root", () -> tempRepo.toAbsolutePath().toString());
    }

    @TestConfiguration
    static class ScriptedLlmConfiguration {

        @Bean
        LlmClient llmClient(PromptLibrary prompts) {
            return new ScriptedLlmClient(new TemplateLlmClient(prompts));
        }
    }

    @Autowired
    private OrchestrationEngine engine;

    @Autowired
    private ChangeApplier changeApplier;

    @Autowired
    private com.schwab.orchestrator.checkpoint.CheckpointService checkpointService;

    @Autowired
    private AuditEventRepository auditEventRepository;

    @Autowired
    private LlmClient llmClient;

    private ScriptedLlmClient scripted() {
        return (ScriptedLlmClient) llmClient;
    }

    @AfterEach
    void clearScript() {
        scripted().reset();
    }

    @Test
    void apply_writesTheApprovedFilesIntoTheRepository() throws Exception {
        String runId = driveToPassed();

        List<String> written = changeApplier.apply(runId);

        assertThat(written).isNotEmpty();
        for (String path : written) {
            Path file = tempRepo.resolve(path);
            assertThat(Files.exists(file)).as("%s should have been written", path).isTrue();
            assertThat(Files.readString(file)).isNotBlank();
        }
        // The offline templates produce a real record and a real test class for it.
        assertThat(written).anySatisfy(path -> assertThat(path).endsWith("LinkStatusResponse.java"));
        assertThat(Files.readString(tempRepo.resolve(written.stream()
                .filter(p -> p.endsWith("LinkStatusResponse.java")).findFirst().orElseThrow())))
                .contains("public record LinkStatusResponse");

        assertThat(auditEventRepository.findByRunIdOrderByTimestampAsc(runId))
                .anySatisfy(event -> assertThat(event.getEventType())
                        .isEqualTo(AuditEventType.CHANGE_APPLIED));
    }

    @Test
    void apply_writesBothTheImplementationAndItsTests() {
        String runId = driveToPassed();

        List<String> written = changeApplier.apply(runId);

        assertThat(written).anySatisfy(path -> assertThat(path).contains("src/main/java"));
        assertThat(written).anySatisfy(path -> assertThat(path).contains("src/test/java"));
    }

    @Test
    void apply_recordsInTheCommittedStateThatTheChangeWasApplied() {
        String runId = driveToPassed();

        changeApplier.apply(runId);

        // The run settled and was checkpointed before apply was called, so without a further capture
        // the committed record would show a PASSED run and no evidence the code ever landed.
        assertThat(checkpointService.readCommitted(runId))
                .get()
                .satisfies(snapshot -> assertThat(snapshot.auditTrail())
                        .extracting(com.schwab.orchestrator.checkpoint.RunSnapshot.EventSnapshot::eventType)
                        .contains("CHANGE_APPLIED"));
    }

    @Test
    void apply_refusesARunThatHasNotPassed() {
        // Stops at the design approval gate, so nothing is approved yet.
        RunEntity run = engine.startRun("greenfield", "Add custom alias support.");

        assertThatThrownBy(() -> changeApplier.apply(run.getId()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("only a PASSED run may be applied");
    }

    @Test
    void apply_refusesToWriteOutsideTheConfiguredSourceRoots() {
        scripted().script("IMPLEMENTATION", """
                ## Change Summary
                Adds a helper.

                ### FILE: ../../../../tmp/escaped.java
                ```java
                public class Escaped {
                }
                ```
                """, 1);
        String runId = driveToPassed();

        assertThatThrownBy(() -> changeApplier.apply(runId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Refusing to write outside");
    }

    @Test
    void apply_refusesAPathInsideTheRepoButOutsideTheSourceRoots() {
        scripted().script("IMPLEMENTATION", """
                ## Change Summary
                Adds a build file.

                ### FILE: pom.xml
                ```xml
                <project/>
                ```
                """, 1);
        String runId = driveToPassed();

        assertThatThrownBy(() -> changeApplier.apply(runId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("outside the configured source and test roots");
        assertThat(Files.exists(tempRepo.resolve("pom.xml"))).isFalse();
    }

    private String driveToPassed() {
        RunEntity run = engine.startRun("greenfield",
                "Add an endpoint reporting whether a short link has expired.");
        engine.recordApproval(run.getId(), StageType.ARCHITECTURE, true, "staff-engineer", "ok");
        RunEntity completed = engine.recordApproval(run.getId(), StageType.IMPLEMENTATION, true, "tech-lead", "ok");
        assertThat(completed.getStatus()).isEqualTo(RunStatus.PASSED);
        return run.getId();
    }
}
