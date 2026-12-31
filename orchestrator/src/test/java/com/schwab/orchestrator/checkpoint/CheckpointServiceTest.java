package com.schwab.orchestrator.checkpoint;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.schwab.orchestrator.clarification.ClarificationEntity;
import com.schwab.orchestrator.clarification.ClarificationService;
import com.schwab.orchestrator.core.OrchestrationEngine;
import com.schwab.orchestrator.core.Phase;
import com.schwab.orchestrator.core.RunEntity;
import com.schwab.orchestrator.core.RunStatus;
import com.schwab.orchestrator.core.StageType;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A checkpoint is the record a reviewer or auditor reads instead of the database, so these assert
 * what it actually contains - not merely that a file appeared.
 */
@SpringBootTest
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:checkpoint-test;DB_CLOSE_DELAY=-1",
        "orchestrator.workspace-root=target/test-checkpoints"
})
class CheckpointServiceTest {

    @Autowired
    private OrchestrationEngine engine;

    @Autowired
    private CheckpointService checkpointService;

    @Autowired
    private ClarificationService clarificationService;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void aRunHaltedForApproval_isCheckpointedInInception() throws IOException {
        RunEntity run = engine.startRun("greenfield", "Add a link status endpoint.");

        Path inception = stateDir(run.getId()).resolve("inception.json");
        assertThat(Files.exists(inception)).as("inception checkpoint should exist").isTrue();

        JsonNode json = objectMapper.readTree(Files.readString(inception));
        assertThat(json.get("phase").asText()).isEqualTo("INCEPTION");
        assertThat(json.get("status").asText()).isEqualTo("BLOCKED_ON_APPROVAL");
        assertThat(json.get("runId").asText()).isEqualTo(run.getId());
        // The request that started it all has to be in the record.
        assertThat(json.get("featureRequest").asText()).contains("link status endpoint");
    }

    @Test
    void eachPhaseGetsItsOwnCheckpointAsTheRunProgresses() {
        String runId = driveToCompletion();

        assertThat(stateDir(runId).resolve("inception.json")).exists();
        assertThat(stateDir(runId).resolve("construction.json")).exists();
        assertThat(stateDir(runId).resolve("validation.json")).exists();
        assertThat(stateDir(runId).resolve("current.json")).exists();
    }

    @Test
    void aPhasesCheckpointRecordsThatPhaseCompleting() throws IOException {
        String runId = driveToCompletion();

        // Each phase file must show its own stages passed. Attributing the checkpoint to the phase
        // the run had already moved into would leave inception.json frozen at "awaiting sign-off".
        for (Phase phase : Phase.values()) {
            JsonNode json = objectMapper.readTree(
                    Files.readString(stateDir(runId).resolve(phase.name().toLowerCase() + ".json")));
            assertThat(json.get("phase").asText())
                    .as("%s.json should be attributed to %s", phase.name().toLowerCase(), phase)
                    .isEqualTo(phase.name());

            for (StageType stage : phase.stages()) {
                JsonNode stageNode = json.get("stages").get(stage.ordinal());
                assertThat(stageNode.get("status").asText())
                        .as("%s should be PASSED in %s's own checkpoint", stage, phase)
                        .isEqualTo("PASSED");
            }
        }
    }

    @Test
    void theFinalCheckpointRecordsWhoApprovedWhatAndAgainstWhichContent() throws IOException {
        String runId = driveToCompletion();

        JsonNode json = objectMapper.readTree(Files.readString(stateDir(runId).resolve("current.json")));
        assertThat(json.get("status").asText()).isEqualTo("PASSED");

        JsonNode approvals = json.get("approvals");
        assertThat(approvals).hasSize(2);
        assertThat(approvals).allSatisfy(approval -> {
            assertThat(approval.get("decision").asText()).isEqualTo("GRANTED");
            assertThat(approval.get("approver").asText()).isNotBlank();
            // An approval is only auditable if it names the content it was given against.
            assertThat(approval.get("approvedOutputHash").asText()).isNotBlank();
        });
    }

    @Test
    void theCheckpointRecordsEveryStageWithItsPhaseAndProducedFiles() throws IOException {
        String runId = driveToCompletion();

        JsonNode stages = objectMapper.readTree(Files.readString(stateDir(runId).resolve("current.json")))
                .get("stages");

        assertThat(stages).hasSize(StageType.values().length);
        assertThat(stages).allSatisfy(stage -> {
            assertThat(stage.get("phase").asText()).isNotBlank();
            assertThat(stage.get("status").asText()).isEqualTo("PASSED");
            assertThat(stage.get("outputHash").asText()).isNotBlank();
        });

        // The stages that produce code record which files they produced.
        JsonNode implementation = stages.get(StageType.IMPLEMENTATION.ordinal());
        assertThat(implementation.get("stage").asText()).isEqualTo("IMPLEMENTATION");
        assertThat(implementation.get("producedFiles")).isNotEmpty();
    }

    @Test
    void theCheckpointCarriesTheQuestionsAndTheAnswersGiven() throws IOException {
        RunEntity run = engine.startRun("ambiguous", "Links should expire, somehow.");
        String runId = run.getId();
        for (ClarificationEntity question : clarificationService.openFor(runId)) {
            engine.recordAnswer(runId, question.getId(), "TTL from creation.", "product-owner");
        }

        JsonNode json = objectMapper.readTree(Files.readString(stateDir(runId).resolve("current.json")));
        JsonNode clarifications = json.get("clarifications");

        assertThat(clarifications).isNotEmpty();
        assertThat(clarifications).allSatisfy(clarification -> {
            assertThat(clarification.get("question").asText()).isNotBlank();
            assertThat(clarification.get("whyItMatters").asText()).isNotBlank();
            assertThat(clarification.get("answer").asText()).isEqualTo("TTL from creation.");
            assertThat(clarification.get("answeredBy").asText()).isEqualTo("product-owner");
        });
    }

    @Test
    void theCheckpointIncludesTheFullAuditTrail() throws IOException {
        String runId = driveToCompletion();

        JsonNode auditTrail = objectMapper.readTree(Files.readString(stateDir(runId).resolve("current.json")))
                .get("auditTrail");

        assertThat(auditTrail).isNotEmpty();
        assertThat(auditTrail.get(0).get("eventType").asText()).isEqualTo("RUN_STARTED");
        assertThat(auditTrail.toString()).contains("APPROVAL_GRANTED").contains("RUN_COMPLETED");
    }

    @Test
    void currentPhase_isTheEarliestPhaseNotYetComplete() {
        RunEntity blocked = engine.startRun("greenfield", "Add something.");
        assertThat(checkpointService.snapshot(blocked.getId()).phase()).isEqualTo(Phase.INCEPTION);

        String finished = driveToCompletion();
        assertThat(checkpointService.snapshot(finished).phase()).isEqualTo(Phase.VALIDATION);
    }

    @Test
    void phasesCoverEveryStageExactlyOnce() {
        assertThat(Phase.INCEPTION.stages())
                .containsExactly(StageType.REQUIREMENTS, StageType.ARCHITECTURE);
        assertThat(Phase.CONSTRUCTION.stages())
                .containsExactly(StageType.IMPLEMENTATION, StageType.TEST, StageType.DOCUMENTATION);
        assertThat(Phase.VALIDATION.stages()).containsExactly(StageType.RELEASE_READINESS);

        long covered = java.util.Arrays.stream(Phase.values()).mapToLong(p -> p.stages().size()).sum();
        assertThat(covered).isEqualTo(StageType.values().length);
    }

    private String driveToCompletion() {
        RunEntity run = engine.startRun("greenfield", "Add a link status endpoint.");
        engine.recordApproval(run.getId(), StageType.ARCHITECTURE, true, "staff-engineer", "design ok");
        RunEntity completed = engine.recordApproval(run.getId(), StageType.IMPLEMENTATION, true,
                "tech-lead", "code ok");
        assertThat(completed.getStatus()).isEqualTo(RunStatus.PASSED);
        return run.getId();
    }

    private Path stateDir(String runId) {
        return checkpointService.snapshotPathFor(runId);
    }
}
