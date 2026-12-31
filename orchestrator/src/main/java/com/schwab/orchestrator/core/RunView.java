package com.schwab.orchestrator.core;

import java.util.List;
import java.util.Map;

/**
 * Read-only snapshot of a run's state, as seen by gates, policies, and agents. Includes every
 * clarification a human has answered, so a stage reads the answer rather than re-assuming.
 */
public record RunView(String runId, String scenarioTag, String featureRequest,
                       Map<StageType, StageOutputView> stageOutputs,
                       List<AnsweredQuestion> clarifications) {

    public StageOutputView outputOf(StageType stageType) {
        return stageOutputs.get(stageType);
    }

    public String contentOf(StageType stageType) {
        StageOutputView view = stageOutputs.get(stageType);
        return view == null ? null : view.content();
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
