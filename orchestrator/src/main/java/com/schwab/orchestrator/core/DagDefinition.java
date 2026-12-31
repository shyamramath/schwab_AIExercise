package com.schwab.orchestrator.core;

import com.schwab.orchestrator.gate.GateResult;
import com.schwab.orchestrator.workspace.ProposedChangeParser;
import com.schwab.orchestrator.workspace.ProposedFile;

import java.util.List;
import java.util.Set;

/**
 * The default SDLC pipeline: REQUIREMENTS -> ARCHITECTURE -> IMPLEMENTATION -> {TEST,
 * DOCUMENTATION} (parallel) -> RELEASE_READINESS (sync barrier). Human approval is required
 * at ARCHITECTURE (design sign-off) and IMPLEMENTATION (code-change sign-off before it can be
 * applied to the real codebase) - the two genuinely high-impact actions in this workflow.
 */
public final class DagDefinition {

    private DagDefinition() {
    }

    public static List<StageNode> defaultPipeline() {
        return List.of(
                new StageNode(
                        StageType.REQUIREMENTS,
                        Set.of(),
                        ctx -> GateResult.pass(),
                        ctx -> isBlank(ctx.run().contentOf(StageType.REQUIREMENTS))
                                ? GateResult.fail("Requirements output was empty")
                                : GateResult.pass(),
                        false,
                        2),
                new StageNode(
                        StageType.ARCHITECTURE,
                        Set.of(StageType.REQUIREMENTS),
                        ctx -> requireUpstreamPassed(ctx, StageType.REQUIREMENTS),
                        ctx -> {
                            if (isBlank(ctx.run().contentOf(StageType.ARCHITECTURE))) {
                                return GateResult.fail("Architecture output was empty");
                            }
                            if (!ctx.approvalGranted()) {
                                return GateResult.fail("Architecture sign-off pending human approval");
                            }
                            return GateResult.pass();
                        },
                        true,
                        2),
                new StageNode(
                        StageType.IMPLEMENTATION,
                        Set.of(StageType.ARCHITECTURE),
                        ctx -> requireUpstreamPassed(ctx, StageType.ARCHITECTURE),
                        ctx -> {
                            String content = ctx.run().contentOf(StageType.IMPLEMENTATION);
                            if (isBlank(content)) {
                                return GateResult.fail("Implementation output was empty");
                            }
                            // Prose describing a change is not a change: the stage must yield files.
                            if (ProposedChangeParser.parse(content).isEmpty()) {
                                return GateResult.fail("Implementation produced no files; expected at least one "
                                        + "'### FILE: <path>' block containing the complete file");
                            }
                            if (!ctx.approvalGranted()) {
                                return GateResult.fail("Code change pending human approval before merge");
                            }
                            return GateResult.pass();
                        },
                        true,
                        2),
                new StageNode(
                        StageType.TEST,
                        Set.of(StageType.IMPLEMENTATION),
                        ctx -> requireUpstreamPassed(ctx, StageType.IMPLEMENTATION),
                        ctx -> {
                            String content = ctx.run().contentOf(StageType.TEST);
                            if (isBlank(content)) {
                                return GateResult.fail("Test output was empty");
                            }
                            List<ProposedFile> testFiles = ProposedChangeParser.parse(content);
                            if (testFiles.isEmpty()) {
                                return GateResult.fail("Test stage produced no test files; expected at least one "
                                        + "'### FILE: <path>' block containing the complete test class");
                            }
                            if (testFiles.stream().noneMatch(file -> file.content().contains("@Test"))) {
                                return GateResult.fail("Generated tests do not contain any @Test methods");
                            }
                            return GateResult.pass();
                        },
                        false,
                        2),
                new StageNode(
                        StageType.DOCUMENTATION,
                        Set.of(StageType.IMPLEMENTATION),
                        ctx -> requireUpstreamPassed(ctx, StageType.IMPLEMENTATION),
                        ctx -> isBlank(ctx.run().contentOf(StageType.DOCUMENTATION))
                                ? GateResult.fail("Documentation output was empty")
                                : GateResult.pass(),
                        false,
                        2),
                new StageNode(
                        StageType.RELEASE_READINESS,
                        Set.of(StageType.TEST, StageType.DOCUMENTATION),
                        ctx -> {
                            GateResult testGate = requireUpstreamPassed(ctx, StageType.TEST);
                            if (!testGate.passed()) {
                                return testGate;
                            }
                            return requireUpstreamPassed(ctx, StageType.DOCUMENTATION);
                        },
                        ctx -> {
                            String content = ctx.run().contentOf(StageType.RELEASE_READINESS);
                            if (isBlank(content)) {
                                return GateResult.fail("Release readiness checklist was empty");
                            }
                            if (ctx.hasHighSeverityViolation()) {
                                return GateResult.fail("Open high-severity policy violations block release");
                            }
                            if (!content.contains("GO")) {
                                return GateResult.fail("Release readiness verdict did not state GO/NO-GO");
                            }
                            return GateResult.pass();
                        },
                        false,
                        1)
        );
    }

    private static GateResult requireUpstreamPassed(com.schwab.orchestrator.gate.GateContext ctx, StageType upstream) {
        StageOutputView view = ctx.run().outputOf(upstream);
        if (view == null || view.status() != StageStatus.PASSED) {
            return GateResult.fail("Upstream stage " + upstream + " has not passed yet");
        }
        return GateResult.pass();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
