package com.schwab.orchestrator.workspace;

import com.schwab.orchestrator.config.OrchestratorProperties;
import com.schwab.orchestrator.core.StageType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Persists each stage's output to disk under {@code <workspaceRoot>/<runId>/} so a completed
 * run leaves a reviewable artifact set (requirements, design, proposed code change, tests,
 * docs, release decision) alongside the database record.
 */
@Component
public class ArtifactWriter {

    private static final Logger log = LoggerFactory.getLogger(ArtifactWriter.class);

    private final OrchestratorProperties properties;

    public ArtifactWriter(OrchestratorProperties properties) {
        this.properties = properties;
    }

    public Path workspaceFor(String runId) {
        return Paths.get(properties.workspaceRoot()).resolve(runId).toAbsolutePath();
    }

    public Path repoRoot() {
        return Paths.get(properties.repoRoot()).toAbsolutePath().normalize();
    }

    /** Writes one stage's output. Artifact writing is best-effort: an IO failure must not fail the run. */
    public void writeStageOutput(String runId, StageType stageType, int revision, String content) {
        if (!properties.writeArtifacts() || content == null) {
            return;
        }
        try {
            Path dir = workspaceFor(runId);
            Files.createDirectories(dir);
            String name = "%d-%s%s.md".formatted(stageType.ordinal() + 1,
                    stageType.name().toLowerCase().replace('_', '-'),
                    revision > 0 ? ".rev" + revision : "");
            Files.writeString(dir.resolve(name), content);
        } catch (IOException e) {
            log.warn("Could not write artifact for run {} stage {}: {}", runId, stageType, e.getMessage());
        }
    }
}
