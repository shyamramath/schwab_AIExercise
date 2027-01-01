package com.schwab.orchestrator.gate;

import com.schwab.orchestrator.core.DagDefinition;
import com.schwab.orchestrator.core.RunView;
import com.schwab.orchestrator.core.StageNode;
import com.schwab.orchestrator.core.StageOutputView;
import com.schwab.orchestrator.core.StageStatus;
import com.schwab.orchestrator.core.StageType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class DagDefinitionTest {

    private static final Map<StageType, StageNode> NODES = DagDefinition.defaultPipeline().stream()
            .collect(Collectors.toMap(StageNode::type, n -> n));

    @Test
    void defaultPipeline_coversEveryStageWithAnAcyclicDependencyGraph() {
        assertThat(NODES.keySet()).containsExactlyInAnyOrder(StageType.values());

        // Every dependency must itself be a node, and no node may depend on itself.
        NODES.values().forEach(node -> {
            assertThat(node.dependsOn()).doesNotContain(node.type());
            assertThat(NODES.keySet()).containsAll(node.dependsOn());
        });
    }

    @Test
    void defaultPipeline_runsTestAndDocumentationInParallelAfterImplementation() {
        assertThat(NODES.get(StageType.TEST).dependsOn()).containsExactly(StageType.IMPLEMENTATION);
        assertThat(NODES.get(StageType.DOCUMENTATION).dependsOn()).containsExactly(StageType.IMPLEMENTATION);
        assertThat(NODES.get(StageType.RELEASE_READINESS).dependsOn())
                .containsExactlyInAnyOrder(StageType.TEST, StageType.DOCUMENTATION);
    }

    @Test
    void defaultPipeline_requiresHumanApprovalOnlyForDesignAndCodeChange() {
        Set<StageType> requiringApproval = NODES.values().stream()
                .filter(StageNode::requiresApproval)
                .map(StageNode::type)
                .collect(Collectors.toSet());

        assertThat(requiringApproval)
                .containsExactlyInAnyOrder(StageType.ARCHITECTURE, StageType.IMPLEMENTATION);
    }

    @Test
    void testExitGate_rejectsProseThatProducesNoTestFiles() {
        GateResult result = NODES.get(StageType.TEST).exitGate()
                .evaluate(context(StageType.TEST, "## Test Plan\nWe will test it thoroughly.", true));

        assertThat(result.passed()).isFalse();
        assertThat(result.reason()).contains("no test files");
    }

    @Test
    void testExitGate_rejectsATestFileWithNoTestMethods() {
        String output = """
                ## Changed Files

                ### FILE: urlshortener/src/test/java/com/schwab/urlshortener/NothingTest.java
                ```java
                package com.schwab.urlshortener;

                class NothingTest {
                    void thisIsNotATest() {
                    }
                }
                ```
                """;

        GateResult result = NODES.get(StageType.TEST).exitGate()
                .evaluate(context(StageType.TEST, output, true));

        assertThat(result.passed()).isFalse();
        assertThat(result.reason()).contains("@Test");
    }

    @Test
    void testExitGate_acceptsARealTestFile() {
        String output = """
                ### FILE: urlshortener/src/test/java/com/schwab/urlshortener/RealTest.java
                ```java
                package com.schwab.urlshortener;

                import org.junit.jupiter.api.Test;

                class RealTest {
                    @Test
                    void itAsserts() {
                        org.junit.jupiter.api.Assertions.assertEquals(2, 1 + 1);
                    }
                }
                ```
                """;

        assertThat(NODES.get(StageType.TEST).exitGate()
                .evaluate(context(StageType.TEST, output, true)).passed()).isTrue();
    }

    @Test
    void implementationExitGate_rejectsProseThatProducesNoFiles() {
        GateResult result = NODES.get(StageType.IMPLEMENTATION).exitGate()
                .evaluate(context(StageType.IMPLEMENTATION,
                        "## Change Summary\nWe would add a method to UrlService.", true));

        assertThat(result.passed()).isFalse();
        assertThat(result.reason()).contains("no files");
    }

    @Test
    void releaseGate_blocksOnOpenHighSeverityViolation() {
        GateContext context = new GateContext(
                runViewWith(StageType.RELEASE_READINESS, "## Verdict\nGO - everything passed."),
                StageType.RELEASE_READINESS, true,
                List.of(new PolicyViolation("no-secrets-in-output", PolicyViolation.Severity.HIGH,
                        StageType.RELEASE_READINESS, "credential detected")));

        GateResult result = NODES.get(StageType.RELEASE_READINESS).exitGate().evaluate(context);

        assertThat(result.passed()).isFalse();
        assertThat(result.reason()).contains("high-severity");
    }

    @Test
    void releaseGate_requiresAnExplicitVerdict() {
        GateResult result = NODES.get(StageType.RELEASE_READINESS).exitGate()
                .evaluate(context(StageType.RELEASE_READINESS, "## Verdict\nProbably fine.", true));

        assertThat(result.passed()).isFalse();
    }

    @Test
    void architectureGate_blocksUntilApprovalIsGranted() {
        String design = "## Impacted Components\n- UrlService";

        assertThat(NODES.get(StageType.ARCHITECTURE).exitGate()
                .evaluate(context(StageType.ARCHITECTURE, design, false)).passed()).isFalse();
        assertThat(NODES.get(StageType.ARCHITECTURE).exitGate()
                .evaluate(context(StageType.ARCHITECTURE, design, true)).passed()).isTrue();
    }

    @Test
    void entryGate_refusesDispatchUntilUpstreamHasPassed() {
        RunView empty = new RunView("run-1", "greenfield", "request", Map.of(), List.of(), List.of());

        GateResult result = NODES.get(StageType.ARCHITECTURE).entryGate()
                .evaluate(new GateContext(empty, StageType.ARCHITECTURE, false, List.of()));

        assertThat(result.passed()).isFalse();
        assertThat(result.reason()).contains("REQUIREMENTS");
    }

    private static GateContext context(StageType stage, String content, boolean approved) {
        return new GateContext(runViewWith(stage, content), stage, approved, List.of());
    }

    private static RunView runViewWith(StageType stage, String content) {
        return new RunView("run-1", "greenfield", "request",
                Map.of(stage, new StageOutputView(stage, StageStatus.RUNNING, content, "hash")),
                List.of(), List.of());
    }
}
