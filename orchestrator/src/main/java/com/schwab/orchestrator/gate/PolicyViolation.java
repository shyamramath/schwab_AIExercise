package com.schwab.orchestrator.gate;

import com.schwab.orchestrator.core.StageType;

public record PolicyViolation(String ruleName, Severity severity, StageType stageType, String message) {

    public enum Severity {
        LOW, MEDIUM, HIGH
    }
}
