package com.schwab.orchestrator.agent;

import com.schwab.orchestrator.core.RunView;
import com.schwab.orchestrator.core.StageType;

import java.nio.file.Path;

/**
 * Everything an agent needs to do its stage's work: the run so far, which stage it's
 * executing, and (for ImplementationAgent/ArchitectAgent) filesystem handles into the
 * sandboxed run workspace and the real urlshortener source tree it may need to read.
 */
public record AgentContext(String runId, String scenarioTag, StageType stage, RunView run,
                            Path workspaceDir, Path repoRootDir) {
}
