package com.schwab.orchestrator.verify;

/**
 * Outcome of compiling and testing a proposed change.
 *
 * <p>{@code SKIPPED} is deliberately distinct from {@code PASSED}: a build tool that could not run
 * is not evidence that the code works, and recording it as a pass would let an environment problem
 * quietly become an approval.
 */
public record VerificationResult(Status status, String summary, String buildOutput) {

    public enum Status {
        PASSED,
        FAILED,
        SKIPPED
    }

    public static VerificationResult passed(String buildOutput) {
        return new VerificationResult(Status.PASSED, "the proposed change compiles and its tests pass",
                buildOutput);
    }

    public static VerificationResult failed(String summary, String buildOutput) {
        return new VerificationResult(Status.FAILED, summary, buildOutput);
    }

    public static VerificationResult skipped(String reason) {
        return new VerificationResult(Status.SKIPPED, reason, "");
    }

    public boolean isFailure() {
        return status == Status.FAILED;
    }

    /** What the agent is told on a retry: the verdict plus the build errors it has to fix. */
    public String asRetryFeedback() {
        return summary + (buildOutput == null || buildOutput.isBlank() ? "" : "\n" + buildOutput);
    }
}
