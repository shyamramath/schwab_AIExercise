package com.schwab.orchestrator.core;

public class RunNotFoundException extends RuntimeException {

    public RunNotFoundException(String runId) {
        super("No run exists with id '" + runId + "'");
    }
}
