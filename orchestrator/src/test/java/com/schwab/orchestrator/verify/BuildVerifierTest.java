package com.schwab.orchestrator.verify;

import com.schwab.orchestrator.config.OrchestratorProperties;
import com.schwab.orchestrator.core.StageType;
import com.schwab.orchestrator.workspace.ProposedFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verification is the gate that separates code that looks right from code that builds, so these
 * use a real build against a real (tiny) project rather than mocking the process.
 *
 * <p>The sandbox is a throwaway copy, which these also assert: the source project must come back
 * unmodified whether the change compiled or not.
 */
class BuildVerifierTest {

    @TempDir
    Path project;

    /** A verifier whose "build" is a shell check, so these tests do not take minutes. */
    private BuildVerifier verifierRunning(List<String> command) {
        return new BuildVerifier(new OrchestratorProperties(null, null, "src", "", null, null, null,
                0, 0, false, 0, true, command, null, 60, 40, false, false));
    }

    private void seedProject() throws IOException {
        Files.createDirectories(project.resolve("src"));
        Files.writeString(project.resolve("src/Existing.java"), "class Existing { }\n");
    }

    @Test
    @Timeout(120)
    void verify_passesWhenTheBuildSucceeds() throws IOException {
        seedProject();
        BuildVerifier verifier = verifierRunning(List.of("sh", "-c", "test -f src/Added.java"));

        VerificationResult result = verifier.verify(StageType.IMPLEMENTATION, project,
                List.of(new ProposedFile("src/Added.java", "class Added { }\n")));

        assertThat(result.status()).isEqualTo(VerificationResult.Status.PASSED);
        assertThat(result.isFailure()).isFalse();
    }

    @Test
    @Timeout(120)
    void verify_failsWhenTheBuildFailsAndReportsWhy() throws IOException {
        seedProject();
        BuildVerifier verifier = verifierRunning(
                List.of("sh", "-c", "echo 'Added.java:1: error: cannot find symbol' >&2; exit 1"));

        VerificationResult result = verifier.verify(StageType.IMPLEMENTATION, project,
                List.of(new ProposedFile("src/Added.java", "class Added { Missing m; }\n")));

        assertThat(result.isFailure()).isTrue();
        assertThat(result.summary()).contains("the build failed");
        // The agent has to be told what to fix, not just that something broke.
        assertThat(result.asRetryFeedback()).contains("cannot find symbol");
    }

    @Test
    @Timeout(120)
    void verify_neverModifiesTheProjectItVerifies() throws IOException {
        seedProject();
        BuildVerifier verifier = verifierRunning(List.of("sh", "-c", "exit 1"));

        verifier.verify(StageType.IMPLEMENTATION, project, List.of(
                new ProposedFile("src/Added.java", "class Added { }\n"),
                new ProposedFile("src/Existing.java", "class Existing { int rewritten; }\n")));

        // The rejected change must exist nowhere a human could mistake it for the real source.
        assertThat(Files.exists(project.resolve("src/Added.java"))).isFalse();
        assertThat(Files.readString(project.resolve("src/Existing.java")))
                .isEqualTo("class Existing { }\n");
    }

    @Test
    @Timeout(120)
    void verify_appliesTheProposedFilesIntoTheSandbox() throws IOException {
        seedProject();
        // Passes only if the sandbox really contains the proposed content.
        BuildVerifier verifier = verifierRunning(
                List.of("sh", "-c", "grep -q 'int rewritten' src/Existing.java && test -f src/new/Deep.java"));

        VerificationResult result = verifier.verify(StageType.IMPLEMENTATION, project, List.of(
                new ProposedFile("src/Existing.java", "class Existing { int rewritten; }\n"),
                new ProposedFile("src/new/Deep.java", "class Deep { }\n")));

        assertThat(result.status()).isEqualTo(VerificationResult.Status.PASSED);
    }

    @Test
    @Timeout(120)
    void verify_refusesAFileResolvingOutsideTheSandbox() throws IOException {
        seedProject();
        BuildVerifier verifier = verifierRunning(List.of("sh", "-c", "exit 0"));

        VerificationResult result = verifier.verify(StageType.IMPLEMENTATION, project,
                List.of(new ProposedFile("../escaped.java", "class Escaped { }\n")));

        assertThat(result.isFailure()).isTrue();
        assertThat(result.summary()).contains("outside the sandbox");
        assertThat(Files.exists(project.getParent().resolve("escaped.java"))).isFalse();
    }

    @Test
    @Timeout(120)
    void verify_treatsATimeoutAsAFailureRatherThanAPass() throws IOException {
        seedProject();
        BuildVerifier verifier = new BuildVerifier(new OrchestratorProperties(null, null, "src", "", null,
                null, null, 0, 0, false, 0, true, List.of("sh", "-c", "sleep 30"), null, 1, 40, false, false));

        VerificationResult result = verifier.verify(StageType.IMPLEMENTATION, project,
                List.of(new ProposedFile("src/Added.java", "class Added { }\n")));

        assertThat(result.isFailure()).isTrue();
        assertThat(result.summary()).contains("did not finish within");
    }

    @Test
    void verify_isSkippedRatherThanPassedWhenDisabled() throws IOException {
        seedProject();
        BuildVerifier disabled = new BuildVerifier(OrchestratorProperties.defaults());

        VerificationResult result = disabled.verify(StageType.IMPLEMENTATION, project,
                List.of(new ProposedFile("src/Added.java", "class Added { }\n")));

        // Not PASSED: a build that never ran is not evidence the code works.
        assertThat(result.status()).isEqualTo(VerificationResult.Status.SKIPPED);
        assertThat(result.isFailure()).isFalse();
    }

    @Test
    @Timeout(120)
    void verify_isSkippedWhenTheBuildToolCannotBeRun() throws IOException {
        seedProject();
        BuildVerifier verifier = verifierRunning(List.of("definitely-not-a-real-build-tool"));

        VerificationResult result = verifier.verify(StageType.IMPLEMENTATION, project,
                List.of(new ProposedFile("src/Added.java", "class Added { }\n")));

        // An unrunnable tool is an environment problem, not a verdict on the change.
        assertThat(result.status()).isEqualTo(VerificationResult.Status.SKIPPED);
        assertThat(result.summary()).contains("could not run");
    }

    @Test
    void verify_isSkippedWhenThereAreNoFiles() throws IOException {
        seedProject();

        assertThat(verifierRunning(List.of("sh", "-c", "exit 0")).verify(StageType.IMPLEMENTATION, project, List.of()).status())
                .isEqualTo(VerificationResult.Status.SKIPPED);
    }
}
