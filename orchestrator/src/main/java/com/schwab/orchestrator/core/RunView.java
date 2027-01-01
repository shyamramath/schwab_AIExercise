package com.schwab.orchestrator.core;

import java.util.List;
import java.util.Map;

/**
 * Read-only snapshot of a run's state, as seen by gates, policies, and agents. Includes every
 * clarification a human has answered, so a stage reads the answer rather than re-assuming.
 */
public record RunView(String runId, String scenarioTag, String featureRequest,
                       Map<StageType, StageOutputView> stageOutputs,
                       List<AnsweredQuestion> clarifications,
                       List<ReviewerFeedback> reviewerFeedback) {

    public StageOutputView outputOf(StageType stageType) {
        return stageOutputs.get(stageType);
    }

    public String contentOf(StageType stageType) {
        StageOutputView view = stageOutputs.get(stageType);
        return view == null ? null : view.content();
    }

    /** Rejections of this stage's earlier output, rendered for the agent that must now fix them. */
    public String reviewerFeedbackBlock(StageType stage) {
        List<ReviewerFeedback> forStage = reviewerFeedback.stream()
                .filter(feedback -> feedback.stage() == stage)
                .toList();
        if (forStage.isEmpty()) {
            return "(this stage has not been rejected; there is no reviewer feedback to address)";
        }
        StringBuilder sb = new StringBuilder();
        for (ReviewerFeedback feedback : forStage) {
            sb.append("- Revision ").append(feedback.revision()).append(" was REJECTED by ")
                    .append(feedback.approver()).append(":\n  ").append(feedback.comment()).append('\n');
        }
        return sb.toString();
    }

    /** The answered clarifications rendered for an agent prompt, or a note that there are none. */
    public String answeredQuestionsBlock() {
        if (clarifications.isEmpty()) {
            return "(no clarifications were needed on this run)";
        }
        StringBuilder sb = new StringBuilder();
        for (AnsweredQuestion answered : clarifications) {
            sb.append("- Q: ").append(answered.question()).append('\n')
                    .append("  ANSWER (from ").append(answered.answeredBy()).append("): ")
                    .append(answered.answer()).append('\n');
        }
        return sb.toString();
    }
}
