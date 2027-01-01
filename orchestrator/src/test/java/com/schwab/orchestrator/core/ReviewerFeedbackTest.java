package com.schwab.orchestrator.core;

import com.schwab.orchestrator.agent.PromptedAgent;
import com.schwab.orchestrator.prompt.PromptLibrary;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Rejecting a stage has to be a correction, not another roll of the dice. Without the reviewer's
 * reasoning reaching the re-planned stage, a rollback discards the work and re-runs the agent with
 * identical inputs - and with a revision budget, a second rejection aborts the run. These pin the
 * path from "a human said why" to "the agent is told why".
 */
@SpringBootTest
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:feedback-test;DB_CLOSE_DELAY=-1",
        "orchestrator.max-revisions=2"
})
class ReviewerFeedbackTest {

    private static final String REJECTION =
            "The DataIntegrityViolationException catch is inside @Transactional, so the retry cannot work.";

    @Autowired
    private OrchestrationEngine engine;

    @Autowired
    private RunStateService runStateService;

    @Autowired
    private PromptLibrary prompts;

    @Test
    void rejectingAStage_putsTheReviewersReasonIntoTheRunState() {
        RunEntity run = engine.startRun("greenfield", "Add the link creation endpoint.");
        engine.recordApproval(run.getId(), StageType.ARCHITECTURE, false, "staff-engineer", REJECTION);

        assertThat(runStateService.snapshot(run.getId()).reviewerFeedback())
                .singleElement()
                .satisfies(feedback -> {
                    assertThat(feedback.stage()).isEqualTo(StageType.ARCHITECTURE);
                    assertThat(feedback.revision()).isZero();
                    assertThat(feedback.approver()).isEqualTo("staff-engineer");
                    assertThat(feedback.comment()).isEqualTo(REJECTION);
                });
    }

    @Test
    void theFeedbackBlockNamesTheRevisionAndTheReason() {
        RunEntity run = engine.startRun("greenfield", "Add the link creation endpoint.");
        engine.recordApproval(run.getId(), StageType.ARCHITECTURE, false, "staff-engineer", REJECTION);

        String block = runStateService.snapshot(run.getId())
                .reviewerFeedbackBlock(StageType.ARCHITECTURE);

        assertThat(block)
                .contains("Revision 0 was REJECTED by staff-engineer")
                .contains(REJECTION);
    }

    @Test
    void feedbackIsScopedToTheStageItRejected() {
        RunEntity run = engine.startRun("greenfield", "Add the link creation endpoint.");
        engine.recordApproval(run.getId(), StageType.ARCHITECTURE, false, "staff-engineer", REJECTION);

        RunView snapshot = runStateService.snapshot(run.getId());

        // The implementation agent must not be handed a design rejection as though it were its own.
        assertThat(snapshot.reviewerFeedbackBlock(StageType.IMPLEMENTATION))
                .contains("has not been rejected");
        assertThat(snapshot.reviewerFeedbackBlock(StageType.ARCHITECTURE)).contains(REJECTION);
    }

    @Test
    void aRunWithNoRejectionsSaysSoRatherThanRenderingNothing() {
        RunEntity run = engine.startRun("greenfield", "Add the link creation endpoint.");

        assertThat(runStateService.snapshot(run.getId()).reviewerFeedbackBlock(StageType.ARCHITECTURE))
                .contains("has not been rejected");
    }

    @Test
    void everyStageAHumanCanRejectIsToldWhenItWasRejected() {
        // If the placeholder is missing from the prompt, the feedback never leaves the run state -
        // which is exactly the gap this exists to close.
        for (StageType stage : new StageType[]{StageType.ARCHITECTURE, StageType.IMPLEMENTATION}) {
            assertThat(prompts.placeholdersIn(PromptedAgent.userPromptName(stage)))
                    .as("%s is an approval gate, so its prompt must carry {{reviewerFeedback}}", stage)
                    .contains("reviewerFeedback");
        }
    }
}
