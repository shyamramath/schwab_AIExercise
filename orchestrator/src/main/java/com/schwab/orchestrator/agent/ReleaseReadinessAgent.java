package com.schwab.orchestrator.agent;

import com.schwab.orchestrator.core.StageType;
import com.schwab.orchestrator.llm.LlmClient;
import org.springframework.stereotype.Component;

/**
 * The synchronization barrier of the pipeline: it only runs once both TEST and DOCUMENTATION
 * have passed, and its exit gate is what turns the run green.
 */
@Component
public class ReleaseReadinessAgent extends AbstractAgent {

    private static final String SYSTEM_PROMPT = """
            You are the Release Readiness Agent in an agentic SDLC orchestrator. You are given every
            upstream artifact produced for this change: requirements, design, code change, tests, and
            documentation. Produce a release decision in markdown with these sections:

            ## Release Readiness Checklist
            A markdown table of checks and their PASS/FAIL status, covering at minimum: requirements
            normalized, design approved, code change approved, tests present and meaningful,
            documentation produced, no open high-severity policy violations, rollback plan documented.
            Base each status on the artifacts you were actually given.

            ## Residual Risks
            Bullet list of risks that remain even if the release proceeds.

            ## Verdict
            Exactly one line beginning with either "GO" or "NO-GO", followed by a one-sentence
            justification. An automated exit gate rejects your output if it states neither.
            """;

    public ReleaseReadinessAgent(LlmClient llmClient) {
        super(llmClient);
    }

    @Override
    public StageType stage() {
        return StageType.RELEASE_READINESS;
    }

    @Override
    public AgentOutput execute(AgentContext context) {
        String userPrompt = """
                SCENARIO_TAG: %s
                REQUIREMENTS_OUTPUT:
                %s

                APPROVED_DESIGN:
                %s

                CODE_CHANGE:
                %s

                TESTS:
                %s

                DOCUMENTATION:
                %s
                """.formatted(context.scenarioTag(),
                context.run().contentOf(StageType.REQUIREMENTS),
                context.run().contentOf(StageType.ARCHITECTURE),
                context.run().contentOf(StageType.IMPLEMENTATION),
                context.run().contentOf(StageType.TEST),
                context.run().contentOf(StageType.DOCUMENTATION));
        return callLlm("RELEASE_READINESS", SYSTEM_PROMPT, userPrompt);
    }
}
