package com.schwab.orchestrator.gate;

import com.schwab.orchestrator.core.StageType;
import com.schwab.orchestrator.gate.rules.DependencyAllowlistRule;
import com.schwab.orchestrator.gate.rules.NoDestructiveSchemaChangeRule;
import com.schwab.orchestrator.gate.rules.NoSecretsInOutputRule;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Runs every registered {@link PolicyRule} against a stage's output. A violation does not
 * necessarily fail the stage outright; HIGH severity violations force the stage into
 * BLOCKED_ON_APPROVAL (see OrchestrationEngine) so a human reviews before anything proceeds.
 */
@Component
public class PolicyEngine {

    private final List<PolicyRule> rules = List.of(
            new NoSecretsInOutputRule(),
            new NoDestructiveSchemaChangeRule(),
            new DependencyAllowlistRule());

    public List<PolicyViolation> evaluate(StageType stageType, String content) {
        return rules.stream()
                .map(rule -> rule.evaluate(stageType, content))
                .filter(java.util.Optional::isPresent)
                .map(java.util.Optional::get)
                .toList();
    }
}
