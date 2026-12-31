package com.schwab.orchestrator.gate.rules;

import com.schwab.orchestrator.core.StageType;
import com.schwab.orchestrator.gate.PolicyRule;
import com.schwab.orchestrator.gate.PolicyViolation;

import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Change-control guardrail: a destructive schema operation (DROP TABLE/COLUMN, TRUNCATE) proposed
 * by the implementation agent is flagged as high severity so it always routes through human
 * approval rather than being silently auto-merged.
 *
 * <p>The match is textual and deliberately conservative: it fires on any mention of these
 * operations in the proposed change, including one inside prose that merely claims none are
 * issued. That direction of error is the safe one here - the cost is an extra human review, while
 * the cost of a miss is an unreviewed destructive migration. A production version would parse the
 * migration files rather than the agent's narrative.
 */
public class NoDestructiveSchemaChangeRule implements PolicyRule {

    private static final Pattern DESTRUCTIVE_PATTERN = Pattern.compile(
            "(?i)\\b(DROP\\s+TABLE|DROP\\s+COLUMN|TRUNCATE\\s+TABLE)\\b");

    @Override
    public String name() {
        return "no-destructive-schema-change-without-approval";
    }

    @Override
    public Optional<PolicyViolation> evaluate(StageType stageType, String content) {
        if (stageType == StageType.IMPLEMENTATION && content != null && DESTRUCTIVE_PATTERN.matcher(content).find()) {
            return Optional.of(new PolicyViolation(name(), PolicyViolation.Severity.HIGH, stageType,
                    "Implementation proposes a destructive schema change; requires explicit human approval"));
        }
        return Optional.empty();
    }
}
