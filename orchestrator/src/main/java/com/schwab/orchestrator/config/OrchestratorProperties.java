package com.schwab.orchestrator.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;
import java.util.Map;

/**
 * Everything that makes a deployment of this orchestrator specific to one project lives here or in
 * the markdown prompt library - never in the orchestration code.
 *
 * @param workspaceRoot  directory under which each run's artifacts are written
 * @param repoRoot       repository root the agents read real source from for brownfield context
 * @param sourceRoot     path, relative to {@code repoRoot}, of the source tree agents read and change
 * @param basePackagePath path, relative to {@code sourceRoot}, that focus files are named against
 * @param focusFiles     per scenario tag, the existing files to show the design agent as real context
 * @param promptDir      optional directory of {@code .md} prompt overrides, layered over the defaults
 * @param maxRevisions   how many times a stage may be rolled back and re-planned before the run aborts
 * @param maxClarificationRounds how many times one stage may stop to ask a human before it must proceed
 * @param stageThreads   size of the pool used to run independent stages (TEST/DOCUMENTATION) in parallel
 * @param writeArtifacts whether stage outputs are also written to disk under {@code workspaceRoot}
 * @param verifyBuild    whether a proposed change is compiled and tested before a human reviews it
 * @param verifyCommand  the build command run against the sandbox copy, e.g. {@code mvn -q -B test}
 * @param verifyCommandImplementation command for the implementation stage, which has no tests of
 *                       its own yet; falls back to {@code verifyCommand} when unset
 * @param verifyTimeoutSeconds how long that build may take before it is treated as failed
 * @param verifyOutputLines how many trailing lines of build output are fed back to the agent
 * @param checkpointEnabled whether run state is snapshotted to JSON at each phase boundary
 * @param checkpointCommit  whether those snapshots are also committed to git
 */
@ConfigurationProperties(prefix = "orchestrator")
public record OrchestratorProperties(String workspaceRoot, String repoRoot, String sourceRoot,
                                      String basePackagePath, Map<String, List<String>> focusFiles,
                                      Map<String, List<String>> skills, String promptDir, int maxRevisions,
                                      int stageThreads, boolean writeArtifacts, int maxClarificationRounds,
                                      boolean verifyBuild, List<String> verifyCommand,
                                      List<String> verifyCommandImplementation,
                                      int verifyTimeoutSeconds, int verifyOutputLines,
                                      boolean checkpointEnabled, boolean checkpointCommit) {

    public OrchestratorProperties {
        verifyCommand = verifyCommand == null || verifyCommand.isEmpty()
                ? List.of("mvn", "-q", "-B", "test")
                : List.copyOf(verifyCommand);
        verifyCommandImplementation = verifyCommandImplementation == null
                || verifyCommandImplementation.isEmpty()
                ? verifyCommand
                : List.copyOf(verifyCommandImplementation);
        verifyTimeoutSeconds = verifyTimeoutSeconds <= 0 ? 300 : verifyTimeoutSeconds;
        verifyOutputLines = verifyOutputLines <= 0 ? 60 : verifyOutputLines;
        workspaceRoot = workspaceRoot == null ? "runs" : workspaceRoot;
        repoRoot = repoRoot == null ? "." : repoRoot;
        sourceRoot = sourceRoot == null ? "" : sourceRoot;
        basePackagePath = basePackagePath == null ? "" : basePackagePath;
        focusFiles = focusFiles == null ? Map.of() : Map.copyOf(focusFiles);
        skills = skills == null ? Map.of() : Map.copyOf(skills);
        maxRevisions = maxRevisions <= 0 ? 1 : maxRevisions;
        stageThreads = stageThreads <= 0 ? 4 : stageThreads;
        maxClarificationRounds = maxClarificationRounds <= 0 ? 2 : maxClarificationRounds;
    }

    /**
     * The test tree matching {@code sourceRoot}, by the Maven convention of src/main -> src/test.
     * Derived rather than configured: two settings that must agree are two settings that can
     * disagree.
     */
    public String testSourceRoot() {
        return sourceRoot.contains("src/main/") ? sourceRoot.replace("src/main/", "src/test/") : "";
    }

    /** Every value at its default - the canonical constructor normalises nulls and non-positives. */
    public static OrchestratorProperties defaults() {
        return new OrchestratorProperties(null, null, null, null, null, null, null, 0, 0, false, 0,
                false, null, null, 0, 0, false, false);
    }

    /** The build command to verify a given stage's output with. */
    public List<String> verifyCommandFor(String stageName) {
        return "IMPLEMENTATION".equals(stageName) ? verifyCommandImplementation : verifyCommand;
    }

    /** The engineering standards configured for a stage, in the order they should be presented. */
    public List<String> skillsFor(String stageName) {
        return skills.getOrDefault(stageName, List.of());
    }

    /** The files to show the design agent for this scenario tag, or none if the tag is unknown. */
    public List<String> focusFilesFor(String scenarioTag) {
        return focusFiles.getOrDefault(scenarioTag, List.of());
    }
}
