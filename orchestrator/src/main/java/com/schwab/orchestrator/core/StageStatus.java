package com.schwab.orchestrator.core;

public enum StageStatus {
    PENDING,
    RUNNING,
    BLOCKED_ON_APPROVAL,
    BLOCKED_ON_CLARIFICATION,
    PASSED,
    FAILED,
    STALE,
    ROLLED_BACK
}
