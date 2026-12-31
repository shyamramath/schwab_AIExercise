package com.schwab.orchestrator.gate;

import com.schwab.orchestrator.core.StageType;

import java.util.Optional;

/** A single security/compliance/change-control guardrail evaluated against a stage's output. */
public interface PolicyRule {

    String name();

    Optional<PolicyViolation> evaluate(StageType stageType, String content);
}
