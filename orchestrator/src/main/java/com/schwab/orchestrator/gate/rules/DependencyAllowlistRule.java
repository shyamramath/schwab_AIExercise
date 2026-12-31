package com.schwab.orchestrator.gate.rules;

import com.schwab.orchestrator.core.StageType;
import com.schwab.orchestrator.gate.PolicyRule;
import com.schwab.orchestrator.gate.PolicyViolation;

import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Supply-chain guardrail: any new Maven dependency (groupId:artifactId) introduced by the
 * implementation agent must be on an explicit allowlist, otherwise it's flagged for review.
 */
public class DependencyAllowlistRule implements PolicyRule {

    private static final Pattern DEPENDENCY_PATTERN = Pattern.compile(
            "<groupId>([^<]+)</groupId>\\s*<artifactId>([^<]+)</artifactId>");

    private static final List<String> ALLOWED_PREFIXES = List.of(
            "org.springframework", "com.h2database", "com.github.ben-manes.caffeine",
            "com.fasterxml.jackson", "org.junit", "org.mockito", "org.assertj", "com.schwab");

    @Override
    public String name() {
        return "dependency-allowlist";
    }

    @Override
    public Optional<PolicyViolation> evaluate(StageType stageType, String content) {
        if (stageType != StageType.IMPLEMENTATION || content == null) {
            return Optional.empty();
        }
        Matcher matcher = DEPENDENCY_PATTERN.matcher(content);
        while (matcher.find()) {
            String groupId = matcher.group(1).trim();
            boolean allowed = ALLOWED_PREFIXES.stream().anyMatch(groupId::startsWith);
            if (!allowed) {
                return Optional.of(new PolicyViolation(name(), PolicyViolation.Severity.MEDIUM, stageType,
                        "Dependency '" + groupId + ":" + matcher.group(2).trim() + "' is not on the approved allowlist"));
            }
        }
        return Optional.empty();
    }
}
