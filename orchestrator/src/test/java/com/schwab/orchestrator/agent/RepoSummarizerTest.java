package com.schwab.orchestrator.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * These use their own fixture tree so they hold for any target, including one that does not exist
 * yet - the orchestrator must not need the system it is building to already be there.
 * {@code TargetConfigurationTest} covers the real configured tree.
 */
class RepoSummarizerTest {

    @TempDir
    Path repo;

    private void seed() throws IOException {
        Path pkg = repo.resolve("src/main/java/com/example/app/service");
        Files.createDirectories(pkg);
        Files.writeString(pkg.resolve("WidgetService.java"),
                "package com.example.app.service;\n\npublic class WidgetService {\n"
                        + "    public String describe() {\n        return \"widget\";\n    }\n}\n");
        Files.createDirectories(repo.resolve("src/main/java/com/example/app/web"));
        Files.writeString(repo.resolve("src/main/java/com/example/app/web/WidgetController.java"),
                "package com.example.app.web;\n\npublic class WidgetController {\n}\n");
    }

    @Test
    void summarize_listsTheSourceTreeAndInlinesTheFocusFile() throws IOException {
        seed();

        String summary = RepoSummarizer.summarize(repo, "src/main/java", "com/example/app",
                List.of("service/WidgetService.java"));

        assertThat(summary)
                .contains("Source tree: src/main/java")
                .contains("com/example/app/service/WidgetService.java")
                .contains("com/example/app/web/WidgetController.java")
                .contains("## Source: service/WidgetService.java")
                .contains("public String describe()");
    }

    @Test
    void summarize_alsoAcceptsAFocusPathRelativeToTheSourceRoot() throws IOException {
        seed();

        String summary = RepoSummarizer.summarize(repo, "src/main/java", "com/example/app",
                List.of("com/example/app/service/WidgetService.java"));

        assertThat(summary).contains("public String describe()");
    }

    @Test
    void summarize_skipsAFocusFileThatDoesNotExist() throws IOException {
        seed();

        String summary = RepoSummarizer.summarize(repo, "src/main/java", "com/example/app",
                List.of("service/NoSuchService.java"));

        assertThat(summary)
                .contains("Source tree:")
                .doesNotContain("NoSuchService");
    }

    @Test
    void summarize_handlesAnEmptySourceTree() throws IOException {
        // The case that matters when the target system has not been built yet.
        Files.createDirectories(repo.resolve("src/main/java"));

        String summary = RepoSummarizer.summarize(repo, "src/main/java", "com/example/app",
                List.of("service/WidgetService.java"));

        assertThat(summary)
                .contains("Source tree:")
                .doesNotContain("source tree not found");
    }

    @Test
    void summarize_reportsAMissingTreeRatherThanThrowing() {
        assertThat(RepoSummarizer.summarize(null, "src", "", List.of()))
                .contains("no repository root provided");
        assertThat(RepoSummarizer.summarize(repo, "does/not/exist", "", List.of()))
                .contains("source tree not found");
    }
}
