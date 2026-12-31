package com.schwab.orchestrator.gate;

import com.schwab.orchestrator.core.RunView;
import com.schwab.orchestrator.core.StageType;

import java.util.List;

public record GateContext(RunView run, StageType stage, boolean approvalGranted,
                           List<PolicyViolation> violations) {

    public boolean hasHighSeverityViolation() {
        return violations.stream().anyMatch(v -> v.severity() == PolicyViolation.Severity.HIGH);
    }
}
