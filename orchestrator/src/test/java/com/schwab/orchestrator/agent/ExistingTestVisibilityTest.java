package com.schwab.orchestrator.agent;

import com.schwab.orchestrator.config.OrchestratorProperties;
import com.schwab.orchestrator.core.StageType;
import com.schwab.orchestrator.prompt.PromptLibrary;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The TEST stage has to repair tests that a signature change broke, and it cannot rewrite a file it
 * has no copy of. Run run-86e6dc9f proved the failure mode empirically: given only compiler errors
 * it spent six attempts failing on the same three files and invented a test for a class that does
 * not exist, then the run aborted.
 *
 * <p>This is the third time verification scope has cost a run - the whole reactor, then the stage
 * boundary, now context - so the wiring is pinned rather than left to hold by inspection.
 */
class ExistingTestVisibilityTest {

    @TempDir
    Path repo;

    private void seedTest(String name, String body) throws IOException {
        Path dir = repo.resolve("app/src/test/java/com/example/app");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve(name), body);
    }

    @Test
    void summarizeTests_inlinesEveryExistingTestInFull() throws IOException {
        seedTest("WidgetServiceTest.java", """
                package com.example.app;

                class WidgetServiceTest {
                    @Test
                    void itDescribes() {
                        assertThat(new WidgetService().describe()).isEqualTo("widget");
                    }
                }
                """);
        seedTest("OtherTest.java", "package com.example.app;\n\nclass OtherTest { }\n");

        String summary = RepoSummarizer.summarizeTests(repo, "app/src/test/java");

        assertThat(summary)
                .contains("WidgetServiceTest.java")
                .contains("OtherTest.java")
                // full contents, not just names - a name is not enough to emit a corrected version
                .contains("void itDescribes()")
                .contains("isEqualTo(\"widget\")");
    }

    @Test
    void summarizeTests_saysSoWhenNoTestsExistYet() throws IOException {
        Files.createDirectories(repo.resolve("app/src/test/java"));

        assertThat(RepoSummarizer.summarizeTests(repo, "app/src/test/java")).contains("no tests exist yet");
    }

    @Test
    void summarizeTests_reportsAMissingTreeRatherThanThrowing() {
        assertThat(RepoSummarizer.summarizeTests(repo, "app/src/test/java")).contains("no test tree at");
        assertThat(RepoSummarizer.summarizeTests(null, "app/src/test/java"))
                .contains("no test source root configured");
        assertThat(RepoSummarizer.summarizeTests(repo, "")).contains("no test source root configured");
    }

    @Test
    void testSourceRootIsDerivedFromTheSourceRoot() {
        OrchestratorProperties properties = new OrchestratorProperties(null, null,
                "urlshortener/src/main/java", null, null, null, null, 0, 0, false, 0,
                false, null, null, 0, 0, false, false);

        assertThat(properties.testSourceRoot()).isEqualTo("urlshortener/src/test/java");
    }

    @Test
    void testSourceRootIsEmptyWhenTheLayoutIsNotMavenLike() {
        OrchestratorProperties properties = new OrchestratorProperties(null, null, "sources", null, null,
                null, null, 0, 0, false, 0, false, null, null, 0, 0, false, false);

        // Better to report no test tree than to guess at a path that does not exist.
        assertThat(properties.testSourceRoot()).isEmpty();
    }

    @SpringBootTest
    static class WiredIntoThePrompt {

        @Autowired
        private PromptLibrary prompts;

        @Test
        void theTestStagePromptCarriesTheExistingTests() {
            assertThat(prompts.placeholdersIn(PromptedAgent.userPromptName(StageType.TEST)))
                    .as("without this placeholder the test stage cannot see what it must repair")
                    .contains("existingTests");
        }

        @Test
        void theTestStageIsToldToRepairRatherThanDelete() {
            String instructions = prompts.load(PromptedAgent.systemPromptName(StageType.TEST));

            assertThat(instructions)
                    .contains("Repair what the change broke")
                    // the two failure modes actually observed
                    .contains("Do not delete a test to make the build pass")
                    .contains("do not invent a test for a class")
                    .contains("does not appear in the source you were shown");
        }
    }
}
