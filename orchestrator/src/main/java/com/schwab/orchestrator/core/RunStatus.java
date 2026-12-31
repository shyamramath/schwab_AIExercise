package com.schwab.orchestrator.core;

public enum RunStatus {
    RUNNING,
    BLOCKED_ON_APPROVAL,
    BLOCKED_ON_CLARIFICATION,
    PASSED,
    FAILED,
    ABORTED
}
