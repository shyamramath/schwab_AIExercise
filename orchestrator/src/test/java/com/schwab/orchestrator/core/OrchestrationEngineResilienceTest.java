package com.schwab.orchestrator.core;

import com.schwab.orchestrator.audit.AuditEventEntity;
import com.schwab.orchestrator.audit.AuditEventRepository;
import com.schwab.orchestrator.audit.AuditEventType;
import com.schwab.orchestrator.llm.LlmClient;
import com.schwab.orchestrator.llm.ScriptedLlmClient;
import com.schwab.orchestrator.metrics.MetricsService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.TestPropertySource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Exercises the failure paths - gate rejection and retry, permanent failure and re-plan,
 * re-plan budget exhaustion, and a policy guardrail forcing human review - by scripting what
 * the agents' LLM returns.
 */
@SpringBootTest
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:resilience-test;DB_CLOSE_DELAY=-1",
        "spring.main.allow-bean-definition-overriding=true"
})
class OrchestrationEngineResilienceTest {

    private static final String FEATURE_REQUEST = "Add a bulk link-creation endpoint.";

    @TestConfiguration
    static class ScriptedLlmConfiguration {

        @Bean
        LlmClient llmClient(com.schwab.orchestrator.prompt.PromptLibrary prompts) {
            return new ScriptedLlmClient(new com.schwab.orchestrator.llm.TemplateLlmClient(prompts));
        }
    }

    @Autowired
    private OrchestrationEngine engine;

    @Autowired
    private StageExecutionRepository stageExecutionRepository;

    @Autowired
    private AuditEventRepository auditEventRepository;

    @Autowired
    private MetricsService metricsService;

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
    void stage_retriesInPlaceWhenItsExitGateRejectsTheOutput() {
        // The TEST exit gate rejects output with no @Test methods; the first attempt returns prose only.
        scripted().script("TEST", "## Generated Tests\nWe thoroughly verified the behaviour by hand.", 1);

        String runId = driveToCompletion();

        StageExecutionEntity test = execution(runId, StageType.TEST);
        assertThat(test.getStatus()).isEqualTo(StageStatus.PASSED);
        assertThat(test.getAttemptCount()).isEqualTo(2);
        assertThat(test.getRevision()).isZero();
        assertThat(test.getOutputContent()).contains("@Test");

        assertThat(messagesOfType(runId, AuditEventType.STAGE_RETRIED))
                .anySatisfy(message -> assertThat(message)
                        .contains("failed exit gate")
                        .contains("no test files"));
        assertThat(metricsService.forRun(runId).retryCount()).isEqualTo(1);
    }

    @Test
    void stage_rollsBackAndReplansOnceItsRetryBudgetIsExhausted() {
        // Three bad attempts exhausts the TEST node's budget (maxRetries 2), forcing a re-plan;
        // the re-planned revision falls through to the real template agent and passes.
        scripted().script("TEST", "## Generated Tests\nNo executable tests were produced.", 3);

        String runId = driveToCompletion();

        StageExecutionEntity test = execution(runId, StageType.TEST);
        assertThat(test.getStatus()).isEqualTo(StageStatus.PASSED);
        assertThat(test.getRevision()).isEqualTo(1);

        List<AuditEventType> types = eventTypes(runId);
        assertThat(types).contains(AuditEventType.STAGE_FAILED, AuditEventType.STAGE_ROLLED_BACK,
                AuditEventType.STAGE_REPLANNED);
        assertThat(metricsService.forRun(runId).rollbackCount()).isPositive();
    }

    @Test
    void run_abortsWhenAStageCannotBeSalvagedWithinTheReplanBudget() {
        // Enough bad attempts to exhaust both the retry budget and the single re-plan allowed.
        scripted().script("TEST", "## Generated Tests\nNo executable tests were produced.", 12);

        RunEntity run = engine.startRun("greenfield", FEATURE_REQUEST);
        engine.recordApproval(run.getId(), StageType.ARCHITECTURE, true, "staff-engineer", "ok");
        RunEntity finished = engine.recordApproval(run.getId(), StageType.IMPLEMENTATION, true, "tech-lead", "ok");

        assertThat(finished.getStatus()).isEqualTo(RunStatus.ABORTED);
        assertThat(execution(run.getId(), StageType.TEST).getStatus()).isEqualTo(StageStatus.FAILED);
        // The release decision is never reached, so nothing can be released on a failed test stage.
        assertThat(execution(run.getId(), StageType.RELEASE_READINESS).getStatus())
                .isNotEqualTo(StageStatus.PASSED);
        assertThat(messagesOfType(run.getId(), AuditEventType.RUN_ABORTED))
                .anySatisfy(message -> assertThat(message).contains("Re-plan budget exhausted"));
    }

    @Test
    void highSeverityPolicyViolation_forcesHumanReviewOnAStageThatNormallyNeedsNone() {
        scripted().script("DOCUMENTATION", """
                ## Feature Documentation
                Call the endpoint with the shared service credential below.

                api_key = "9f2bc4ad77e1aa3b4c5d6e7f"
                """, 1);

        RunEntity run = engine.startRun("greenfield", FEATURE_REQUEST);
        engine.recordApproval(run.getId(), StageType.ARCHITECTURE, true, "staff-engineer", "ok");
        RunEntity afterImplementation =
                engine.recordApproval(run.getId(), StageType.IMPLEMENTATION, true, "tech-lead", "ok");

        assertThat(afterImplementation.getStatus()).isEqualTo(RunStatus.BLOCKED_ON_APPROVAL);
        assertThat(execution(run.getId(), StageType.DOCUMENTATION).getStatus())
                .isEqualTo(StageStatus.BLOCKED_ON_APPROVAL);
        assertThat(messagesOfType(run.getId(), AuditEventType.POLICY_VIOLATION))
                .anySatisfy(message -> assertThat(message)
                        .contains("[HIGH]")
                        .contains("no-secrets-in-output"));
        assertThat(metricsService.forRun(run.getId()).highSeverityViolationCount()).isPositive();
    }

    @Test
    void agentFailure_isRetriedRatherThanAbortingTheRun() {
        scripted().script("REQUIREMENTS", "", 1); // empty output fails the REQUIREMENTS exit gate

        RunEntity run = engine.startRun("greenfield", FEATURE_REQUEST);

        assertThat(run.getStatus()).isEqualTo(RunStatus.BLOCKED_ON_APPROVAL);
        assertThat(execution(run.getId(), StageType.REQUIREMENTS).getStatus()).isEqualTo(StageStatus.PASSED);
        assertThat(execution(run.getId(), StageType.REQUIREMENTS).getAttemptCount()).isEqualTo(2);
    }

    private String driveToCompletion() {
        RunEntity run = engine.startRun("greenfield", FEATURE_REQUEST);
        engine.recordApproval(run.getId(), StageType.ARCHITECTURE, true, "staff-engineer", "design approved");
        RunEntity completed = engine.recordApproval(run.getId(), StageType.IMPLEMENTATION, true, "tech-lead",
                "code change approved");
        assertThat(completed.getStatus()).isEqualTo(RunStatus.PASSED);
        return run.getId();
    }

    private StageExecutionEntity execution(String runId, StageType stageType) {
        return stageExecutionRepository.findByRunIdAndStageType(runId, stageType).orElseThrow();
    }

    private List<AuditEventType> eventTypes(String runId) {
        return auditEventRepository.findByRunIdOrderByTimestampAsc(runId).stream()
                .map(AuditEventEntity::getEventType)
                .toList();
    }

    private List<String> messagesOfType(String runId, AuditEventType type) {
        return auditEventRepository.findByRunIdOrderByTimestampAsc(runId).stream()
                .filter(e -> e.getEventType() == type)
                .map(AuditEventEntity::getMessage)
                .toList();
    }
}
