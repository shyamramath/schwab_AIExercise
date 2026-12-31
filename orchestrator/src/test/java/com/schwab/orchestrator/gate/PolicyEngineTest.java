package com.schwab.orchestrator.gate;

import com.schwab.orchestrator.core.StageType;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PolicyEngineTest {

    private final PolicyEngine policyEngine = new PolicyEngine();

    @Test
    void evaluate_flagsHardCodedCredentialsAtHighSeverity() {
        String content = """
                ```java
                private static final String KEY = "x";
                api_key = "AKIAIOSFODNN7EXAMPLE";
                ```
                """;

        var violations = policyEngine.evaluate(StageType.IMPLEMENTATION, content);

        assertThat(violations).hasSize(1);
        assertThat(violations.getFirst().severity()).isEqualTo(PolicyViolation.Severity.HIGH);
        assertThat(violations.getFirst().ruleName()).isEqualTo("no-secrets-in-output");
    }

    @Test
    void evaluate_flagsDestructiveSchemaChangeAtHighSeverity() {
        var violations = policyEngine.evaluate(StageType.IMPLEMENTATION,
                "## Migration Notes\nDROP TABLE short_urls;\n");

        assertThat(violations)
                .extracting(PolicyViolation::ruleName)
                .contains("no-destructive-schema-change-without-approval");
        assertThat(violations)
                .anyMatch(v -> v.severity() == PolicyViolation.Severity.HIGH);
    }

    @Test
    void evaluate_flagsDependencyOutsideTheAllowlist() {
        String content = """
                <dependency>
                    <groupId>org.unvetted.library</groupId>
                    <artifactId>magic-core</artifactId>
                </dependency>
                """;

        var violations = policyEngine.evaluate(StageType.IMPLEMENTATION, content);

        assertThat(violations)
                .singleElement()
                .satisfies(v -> {
                    assertThat(v.ruleName()).isEqualTo("dependency-allowlist");
                    assertThat(v.severity()).isEqualTo(PolicyViolation.Severity.MEDIUM);
                    assertThat(v.message()).contains("org.unvetted.library:magic-core");
                });
    }

    @Test
    void evaluate_allowsApprovedSpringDependencies() {
        String content = """
                <dependency>
                    <groupId>org.springframework.boot</groupId>
                    <artifactId>spring-boot-starter-web</artifactId>
                </dependency>
                """;

        assertThat(policyEngine.evaluate(StageType.IMPLEMENTATION, content)).isEmpty();
    }

    @Test
    void evaluate_appliesSchemaAndDependencyRulesOnlyToImplementation() {
        String content = "DROP TABLE short_urls; <groupId>org.unvetted</groupId><artifactId>x</artifactId>";

        assertThat(policyEngine.evaluate(StageType.DOCUMENTATION, content)).isEmpty();
    }

    @Test
    void evaluate_appliesSecretScanningToEveryStage() {
        assertThat(policyEngine.evaluate(StageType.DOCUMENTATION, "-----BEGIN RSA PRIVATE KEY-----"))
                .isNotEmpty();
    }
}
