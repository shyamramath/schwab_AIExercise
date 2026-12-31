package com.schwab.orchestrator.core;

public enum StageStatus {
    PENDING,
    RUNNING,
    BLOCKED_ON_APPROVAL,
    PASSED,
    FAILED,
    STALE,
    ROLLED_BACK
}
