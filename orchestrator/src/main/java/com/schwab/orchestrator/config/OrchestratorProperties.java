package com.schwab.orchestrator.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param workspaceRoot  directory under which each run's artifacts are written
 * @param repoRoot       repository root the agents read real source from for brownfield context
 * @param maxRevisions   how many times a stage may be rolled back and re-planned before the run aborts
 * @param stageThreads   size of the pool used to run independent stages (TEST/DOCUMENTATION) in parallel
 * @param writeArtifacts whether stage outputs are also written to disk under {@code workspaceRoot}
 */
@ConfigurationProperties(prefix = "orchestrator")
public record OrchestratorProperties(String workspaceRoot, String repoRoot, int maxRevisions, int stageThreads,
                                      boolean writeArtifacts) {

    public OrchestratorProperties {
        workspaceRoot = workspaceRoot == null ? "runs" : workspaceRoot;
        repoRoot = repoRoot == null ? "." : repoRoot;
        maxRevisions = maxRevisions <= 0 ? 1 : maxRevisions;
        stageThreads = stageThreads <= 0 ? 4 : stageThreads;
    }
}
