package com.schwab.orchestrator.core;

import java.util.Map;

/**
 * Read-only snapshot of a run's state, as seen by gates, policies, and agents.
 */
public record RunView(String runId, String scenarioTag, String featureRequest,
                       Map<StageType, StageOutputView> stageOutputs) {

    public StageOutputView outputOf(StageType stageType) {
        return stageOutputs.get(stageType);
    }

    public String contentOf(StageType stageType) {
        StageOutputView view = stageOutputs.get(stageType);
        return view == null ? null : view.content();
    }
}
