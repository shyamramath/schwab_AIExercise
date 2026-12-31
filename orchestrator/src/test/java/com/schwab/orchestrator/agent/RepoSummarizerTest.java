package com.schwab.orchestrator.agent;

import com.schwab.orchestrator.workspace.ArtifactWriter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The Architect Agent's brownfield context comes from reading the real urlshortener module, so
 * these assert against the actual repository rather than a fixture - if the configured repo root
 * stops resolving, designs would silently be written against no codebase at all.
 */
@SpringBootTest
class RepoSummarizerTest {

    @Autowired
    private ArtifactWriter artifactWriter;

    @Test
    void summarize_readsTheRealUrlShortenerModuleFromTheConfiguredRepoRoot() {
        String summary = RepoSummarizer.summarizeUrlShortenerModule(artifactWriter.repoRoot(),
                List.of("service/UrlService.java"));

        assertThat(summary)
                .doesNotContain("module source not found")
                .contains("package layout")
                // real files in the module, listed from disk
                .contains("com/schwab/urlshortener/service/UrlService.java")
                .contains("com/schwab/urlshortener/controller/RedirectController.java")
                // and the full source of the requested focus file
                .contains("## Source: service/UrlService.java")
                .contains("public CreateUrlResponse createShortUrl");
    }

    @Test
    void summarize_skipsFocusFilesThatDoNotExistInsteadOfFailing() {
        String summary = RepoSummarizer.summarizeUrlShortenerModule(artifactWriter.repoRoot(),
                List.of("service/NoSuchService.java"));

        assertThat(summary)
                .contains("package layout")
                .doesNotContain("NoSuchService");
    }

    @Test
    void summarize_reportsAMissingRepositoryRatherThanThrowing() {
        assertThat(RepoSummarizer.summarizeUrlShortenerModule(null, List.of()))
                .contains("no repository root provided");
        assertThat(RepoSummarizer.summarizeUrlShortenerModule(Path.of("/nonexistent-repo-root"), List.of()))
                .contains("module source not found");
    }
}
