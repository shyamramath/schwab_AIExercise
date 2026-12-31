package com.schwab.orchestrator.agent;

import com.schwab.orchestrator.config.OrchestratorProperties;
import com.schwab.orchestrator.workspace.ArtifactWriter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The design stage's context comes from reading the real configured source tree, so these assert
 * against the actual repository rather than a fixture - if the configured roots stop resolving,
 * designs would silently be written against no codebase at all.
 */
@SpringBootTest
class RepoSummarizerTest {

    @Autowired
    private ArtifactWriter artifactWriter;

    @Autowired
    private OrchestratorProperties properties;

    @Test
    void summarize_readsTheConfiguredSourceTreeAndTheRequestedFocusFile() {
        String summary = RepoSummarizer.summarize(artifactWriter.repoRoot(), properties.sourceRoot(),
                properties.basePackagePath(), List.of("service/UrlService.java"));

        assertThat(summary)
                .doesNotContain("source tree not found")
                .contains("Source tree:")
                // real files in the module, listed from disk
                .contains("com/schwab/urlshortener/service/UrlService.java")
                .contains("com/schwab/urlshortener/controller/RedirectController.java")
                // and the full source of the requested focus file
                .contains("## Source: service/UrlService.java")
                .contains("public CreateUrlResponse createShortUrl");
    }

    @Test
    void summarize_resolvesFocusFilesRelativeToTheBasePackage() {
        // The same file named from the source root rather than the base package also resolves.
        String summary = RepoSummarizer.summarize(artifactWriter.repoRoot(), properties.sourceRoot(),
                properties.basePackagePath(),
                List.of("com/schwab/urlshortener/service/UrlService.java"));

        assertThat(summary).contains("public CreateUrlResponse createShortUrl");
    }

    @Test
    void summarize_skipsFocusFilesThatDoNotExistInsteadOfFailing() {
        String summary = RepoSummarizer.summarize(artifactWriter.repoRoot(), properties.sourceRoot(),
                properties.basePackagePath(), List.of("service/NoSuchService.java"));

        assertThat(summary)
                .contains("Source tree:")
                .doesNotContain("NoSuchService");
    }

    @Test
    void summarize_reportsAMissingTreeRatherThanThrowing() {
        assertThat(RepoSummarizer.summarize(null, "src", "", List.of()))
                .contains("no repository root provided");
        assertThat(RepoSummarizer.summarize(Path.of("/nonexistent-repo-root"), "src", "", List.of()))
                .contains("source tree not found");
    }
}
