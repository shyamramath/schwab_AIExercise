package com.schwab.orchestrator.clarification;

import com.schwab.orchestrator.audit.AuditEventEntity;
import com.schwab.orchestrator.audit.AuditEventRepository;
import com.schwab.orchestrator.audit.AuditEventType;
import com.schwab.orchestrator.core.OrchestrationEngine;
import com.schwab.orchestrator.core.RunEntity;
import com.schwab.orchestrator.core.RunStateService;
import com.schwab.orchestrator.core.RunStatus;
import com.schwab.orchestrator.core.StageExecutionEntity;
import com.schwab.orchestrator.core.StageExecutionRepository;
import com.schwab.orchestrator.core.StageStatus;
import com.schwab.orchestrator.core.StageType;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The ask-rather-than-assume path: an under-specified request must stop and ask, must not build
 * anything while a question is open, and must carry the answers into every stage downstream.
 */
@SpringBootTest
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:clarify-test;DB_CLOSE_DELAY=-1")
class ClarificationLoopTest {

    private static final String AMBIGUOUS_REQUEST = "Links should expire, somehow. Make it work sensibly.";

    @Autowired
    private OrchestrationEngine engine;

    @Autowired
    private ClarificationService clarificationService;

    @Autowired
    private StageExecutionRepository stageExecutionRepository;

    @Autowired
    private AuditEventRepository auditEventRepository;

    @Autowired
    private RunStateService runStateService;

    @Test
    void anUnderSpecifiedRequest_stopsAndAsksInsteadOfAssuming() {
        RunEntity run = engine.startRun("ambiguous", AMBIGUOUS_REQUEST);

        assertThat(run.getStatus()).isEqualTo(RunStatus.BLOCKED_ON_CLARIFICATION);
        assertThat(execution(run.getId(), StageType.REQUIREMENTS).getStatus())
                .isEqualTo(StageStatus.BLOCKED_ON_CLARIFICATION);

        List<ClarificationEntity> open = clarificationService.openFor(run.getId());
        assertThat(open).isNotEmpty();
        assertThat(open).allSatisfy(question -> {
            assertThat(question.getQuestion()).isNotBlank();
            // Every question must say what changes either way, or a human cannot answer it.
            assertThat(question.getWhyItMatters()).isNotBlank();
            assertThat(question.getStageType()).isEqualTo(StageType.REQUIREMENTS);
            assertThat(question.isAnswered()).isFalse();
        });
    }

    @Test
    void nothingDownstreamRunsWhileAQuestionIsOpen() {
        RunEntity run = engine.startRun("ambiguous", AMBIGUOUS_REQUEST);

        // No design, no code, no tests - the pipeline has not guessed and moved on.
        for (StageType stage : List.of(StageType.ARCHITECTURE, StageType.IMPLEMENTATION, StageType.TEST,
                StageType.DOCUMENTATION, StageType.RELEASE_READINESS)) {
            StageExecutionEntity execution = execution(run.getId(), stage);
            assertThat(execution.getStatus()).isEqualTo(StageStatus.PENDING);
            assertThat(execution.getOutputContent()).isNull();
        }
    }

    @Test
    void answeringEveryQuestion_resumesTheRunAndCarriesTheAnswersDownstream() {
        RunEntity run = engine.startRun("ambiguous", AMBIGUOUS_REQUEST);
        String runId = run.getId();

        RunEntity afterAnswers = answerAll(runId, "product-owner");

        // The stage that asked has re-run and passed, and the run moved on to the design gate.
        assertThat(execution(runId, StageType.REQUIREMENTS).getStatus()).isEqualTo(StageStatus.PASSED);
        assertThat(afterAnswers.getStatus()).isEqualTo(RunStatus.BLOCKED_ON_APPROVAL);
        assertThat(clarificationService.openFor(runId)).isEmpty();

        // The answers are run state now, visible to every stage that follows.
        assertThat(runStateService.snapshot(runId).clarifications())
                .isNotEmpty()
                .allSatisfy(answered -> {
                    assertThat(answered.answer()).isNotBlank();
                    assertThat(answered.answeredBy()).isEqualTo("product-owner");
                });
        assertThat(runStateService.snapshot(runId).answeredQuestionsBlock())
                .contains("ANSWER (from product-owner)");
    }

    @Test
    void answeringPartially_keepsTheStageBlocked() {
        RunEntity run = engine.startRun("ambiguous", AMBIGUOUS_REQUEST);
        String runId = run.getId();
        List<ClarificationEntity> open = clarificationService.openFor(runId);
        assertThat(open).hasSizeGreaterThan(1);

        RunEntity stillBlocked = engine.recordAnswer(runId, open.getFirst().getId(),
                "TTL measured from creation.", "product-owner");

        assertThat(stillBlocked.getStatus()).isEqualTo(RunStatus.BLOCKED_ON_CLARIFICATION);
        assertThat(clarificationService.openFor(runId)).hasSize(open.size() - 1);
        assertThat(execution(runId, StageType.REQUIREMENTS).getStatus())
                .isEqualTo(StageStatus.BLOCKED_ON_CLARIFICATION);
    }

    @Test
    void theRunCompletesOnceAnswersAndApprovalsAreGiven() {
        RunEntity run = engine.startRun("ambiguous", AMBIGUOUS_REQUEST);
        String runId = run.getId();
        answerAll(runId, "product-owner");

        engine.recordApproval(runId, StageType.ARCHITECTURE, true, "staff-engineer", "design approved");
        RunEntity completed = engine.recordApproval(runId, StageType.IMPLEMENTATION, true, "tech-lead",
                "code change approved");

        assertThat(completed.getStatus()).isEqualTo(RunStatus.PASSED);
        // The same questions restated on the re-run must not block it again.
        assertThat(execution(runId, StageType.REQUIREMENTS).getClarificationRounds()).isEqualTo(1);
    }

    @Test
    void theQuestionAndItsAnswerAreBothInTheAuditTrail() {
        RunEntity run = engine.startRun("ambiguous", AMBIGUOUS_REQUEST);
        answerAll(run.getId(), "product-owner");

        List<AuditEventEntity> events = auditEventRepository.findByRunIdOrderByTimestampAsc(run.getId());
        assertThat(events).extracting(AuditEventEntity::getEventType)
                .contains(AuditEventType.CLARIFICATION_REQUESTED, AuditEventType.CLARIFICATION_ANSWERED);

        assertThat(events.stream()
                .filter(e -> e.getEventType() == AuditEventType.CLARIFICATION_ANSWERED)
                .map(AuditEventEntity::getMessage))
                .isNotEmpty()
                .allSatisfy(message -> assertThat(message).contains(" -> "));
    }

    @Test
    void answeringTheSameQuestionTwice_isRejected() {
        RunEntity run = engine.startRun("ambiguous", AMBIGUOUS_REQUEST);
        Long questionId = clarificationService.openFor(run.getId()).getFirst().getId();
        engine.recordAnswer(run.getId(), questionId, "TTL from creation.", "product-owner");

        assertThatThrownBy(() -> engine.recordAnswer(run.getId(), questionId, "Changed my mind.", "someone-else"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("already answered");
    }

    @Test
    void answeringAQuestionThatBelongsToAnotherRun_isRejected() {
        RunEntity first = engine.startRun("ambiguous", AMBIGUOUS_REQUEST);
        RunEntity second = engine.startRun("ambiguous", AMBIGUOUS_REQUEST);
        Long questionOnFirst = clarificationService.openFor(first.getId()).getFirst().getId();

        assertThatThrownBy(() -> engine.recordAnswer(second.getId(), questionOnFirst, "x", "someone"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no open question with id");
    }

    @Test
    void aClearRequestAsksNothingAtAll() {
        RunEntity run = engine.startRun("greenfield",
                "Add an endpoint that creates a short link with a caller-supplied alias, rejecting duplicates.");

        assertThat(clarificationService.forRun(run.getId())).isEmpty();
        assertThat(run.getStatus()).isEqualTo(RunStatus.BLOCKED_ON_APPROVAL);
        assertThat(execution(run.getId(), StageType.REQUIREMENTS).getStatus()).isEqualTo(StageStatus.PASSED);
    }

    private RunEntity answerAll(String runId, String answeredBy) {
        RunEntity run = runStateService.requireRun(runId);
        for (ClarificationEntity question : clarificationService.openFor(runId)) {
            run = engine.recordAnswer(runId, question.getId(),
                    "Answered for test: " + question.getQuestion(), answeredBy);
        }
        return run;
    }

    private StageExecutionEntity execution(String runId, StageType stageType) {
        return stageExecutionRepository.findByRunIdAndStageType(runId, stageType).orElseThrow();
    }
}
