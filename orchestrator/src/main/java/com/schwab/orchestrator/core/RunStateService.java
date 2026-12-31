package com.schwab.orchestrator.core;

import org.springframework.stereotype.Service;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** Builds the read-only {@link RunView} snapshots that gates, policies, and agents see. */
@Service
public class RunStateService {

    private final RunRepository runRepository;
    private final StageExecutionRepository stageExecutionRepository;

    public RunStateService(RunRepository runRepository, StageExecutionRepository stageExecutionRepository) {
        this.runRepository = runRepository;
        this.stageExecutionRepository = stageExecutionRepository;
    }

    public RunEntity requireRun(String runId) {
        return runRepository.findById(runId)
                .orElseThrow(() -> new RunNotFoundException(runId));
    }

    public RunView snapshot(String runId) {
        RunEntity run = requireRun(runId);
        return snapshot(run, stageExecutionRepository.findByRunId(runId));
    }

    public RunView snapshot(RunEntity run, List<StageExecutionEntity> executions) {
        Map<StageType, StageOutputView> outputs = new EnumMap<>(StageType.class);
        for (StageExecutionEntity execution : executions) {
            outputs.put(execution.getStageType(), execution.toView());
        }
        return new RunView(run.getId(), run.getScenarioTag(), run.getFeatureRequest(), Map.copyOf(outputs));
    }

    /** Snapshot with one stage's output overridden - used to evaluate a stage's own exit gate. */
    public RunView withStageOutput(RunView base, StageType stageType, StageStatus status, String content,
                                    String contentHash) {
        Map<StageType, StageOutputView> outputs = new EnumMap<>(base.stageOutputs());
        outputs.put(stageType, new StageOutputView(stageType, status, content, contentHash));
        return new RunView(base.runId(), base.scenarioTag(), base.featureRequest(), Map.copyOf(outputs));
    }
}
