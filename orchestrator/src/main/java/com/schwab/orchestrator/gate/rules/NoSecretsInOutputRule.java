package com.schwab.orchestrator.gate.rules;

import com.schwab.orchestrator.core.StageType;
import com.schwab.orchestrator.gate.PolicyRule;
import com.schwab.orchestrator.gate.PolicyViolation;

import java.util.Optional;
import java.util.regex.Pattern;

/** Security guardrail: block any agent output that looks like it embeds a credential or private key. */
public class NoSecretsInOutputRule implements PolicyRule {

    private static final Pattern SECRET_PATTERN = Pattern.compile(
            "(?i)(api[_-]?key\\s*=\\s*['\"]?[A-Za-z0-9/+]{12,}"
                    + "|BEGIN ((RSA|DSA|EC|OPENSSH) )?PRIVATE KEY"
                    + "|AKIA[0-9A-Z]{16})");

    @Override
    public String name() {
        return "no-secrets-in-output";
    }

    @Override
    public Optional<PolicyViolation> evaluate(StageType stageType, String content) {
        if (content != null && SECRET_PATTERN.matcher(content).find()) {
            return Optional.of(new PolicyViolation(name(), PolicyViolation.Severity.HIGH, stageType,
                    "Generated output appears to contain a hard-coded credential or private key"));
        }
        return Optional.empty();
    }
}
