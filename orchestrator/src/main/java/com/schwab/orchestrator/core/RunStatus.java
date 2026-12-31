package com.schwab.orchestrator.core;

public enum RunStatus {
    RUNNING,
    BLOCKED_ON_APPROVAL,
    PASSED,
    FAILED,
    ABORTED
}
