package com.schwab.orchestrator.config;

import com.schwab.orchestrator.agent.RepoSummarizer;
import com.schwab.orchestrator.workspace.ArtifactWriter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Guards against the configured target roots drifting away from the real tree - a failure mode that
 * would silently leave every design written against no codebase at all, with no error anywhere.
 *
 * <p>Every check is guarded by an assumption, so a deployment whose target does not exist yet skips
 * them rather than failing. The engine's own correctness is covered by tests that bring their own
 * fixture tree; this is only about whether *this* deployment's configuration points at anything.
 */
@SpringBootTest
class TargetConfigurationTest {

    @Autowired
    private ArtifactWriter artifactWriter;

    @Autowired
    private OrchestratorProperties properties;

    private Path sourceTree() {
        return artifactWriter.repoRoot().resolve(properties.sourceRoot());
    }

    /**
     * True once the target has any source at all. A tree that exists but is empty is the legitimate
     * starting state of a from-scratch build: the base package directory appears when the first run's
     * code is applied, so asserting it exists beforehand would fail for the expected reason.
     */
    private boolean targetHasSource() {
        if (!Files.isDirectory(sourceTree())) {
            return false;
        }
        try (var paths = Files.walk(sourceTree())) {
            return paths.anyMatch(path -> path.toString().endsWith(".java"));
        } catch (java.io.IOException e) {
            return false;
        }
    }

    @Test
    void theConfiguredSourceRootResolvesToARealTree() {
        Path sourceTree = sourceTree();
        assumeTrue(Files.isDirectory(sourceTree), "no target source tree at " + sourceTree);

        assertThat(RepoSummarizer.summarize(artifactWriter.repoRoot(), properties.sourceRoot(),
                properties.basePackagePath(), List.of()))
                .doesNotContain("source tree not found");
    }

    @Test
    void theConfiguredBasePackagePathExists() {
        assumeTrue(targetHasSource(), "target has no source yet - nothing built into it so far");
        assumeTrue(!properties.basePackagePath().isBlank(), "no base package configured");

        assertThat(sourceTree().resolve(properties.basePackagePath()))
                .as("base-package-path must exist inside source-root, or every focus file silently misses")
                .isDirectory();
    }

    @Test
    void everyConfiguredFocusFileResolves() {
        assumeTrue(targetHasSource(), "target has no source yet");
        assumeTrue(!properties.focusFiles().isEmpty(), "no focus files configured");

        properties.focusFiles().forEach((scenario, files) -> files.forEach(file -> {
            Path viaBasePackage = sourceTree().resolve(properties.basePackagePath()).resolve(file);
            Path viaSourceRoot = sourceTree().resolve(file);
            assertThat(Files.isRegularFile(viaBasePackage) || Files.isRegularFile(viaSourceRoot))
                    .as("focus file '%s' for scenario '%s' resolves to nothing, so that scenario's "
                            + "design agent is shown no real source", file, scenario)
                    .isTrue();
        }));
    }
}
