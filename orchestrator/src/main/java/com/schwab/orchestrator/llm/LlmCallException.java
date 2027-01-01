package com.schwab.orchestrator.llm;

/**
 * A failed model call, carrying whether the failure is worth working around.
 *
 * <p>The distinction is the point of this class. A rate limit or a 503 is weather - retrying or
 * degrading to deterministic output is a reasonable response. A 401, or a model name that no longer
 * exists, is a configuration error, and silently degrading past it produces the worst possible
 * outcome: a run that looks green, passes its gates, and returns a GO verdict without a single line
 * having been written by a model.
 */
public class LlmCallException extends RuntimeException {

    private final boolean transientFailure;

    public LlmCallException(String message) {
        this(message, true);
    }

    public LlmCallException(String message, boolean transientFailure) {
        super(message);
        this.transientFailure = transientFailure;
    }

    public LlmCallException(String message, Throwable cause) {
        this(message, cause, true);
    }

    public LlmCallException(String message, Throwable cause, boolean transientFailure) {
        super(message, cause);
        this.transientFailure = transientFailure;
    }

    /** True when retrying or falling back is reasonable; false when the call can never succeed as configured. */
    public boolean isTransient() {
        return transientFailure;
    }
}
