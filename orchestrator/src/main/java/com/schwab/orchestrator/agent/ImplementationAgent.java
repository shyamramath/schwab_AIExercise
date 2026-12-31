package com.schwab.orchestrator.agent;

import com.schwab.orchestrator.core.StageType;
import com.schwab.orchestrator.llm.LlmClient;
import org.springframework.stereotype.Component;

@Component
public class ImplementationAgent extends AbstractAgent {

    private static final String SYSTEM_PROMPT = """
            You are the Implementation Agent in an agentic SDLC orchestrator for a Java 21 /
            Spring Boot 3 URL shortener service. You are given the normalized requirements and the
            human-approved design. Produce the proposed code change in markdown with these sections:

            ## Change Summary
            One paragraph: what this change does and how it fits the existing layering
            (controller -> service -> repository).

            ## Changed Files
            For each file, a `### <path under urlshortener/src/...>` heading followed by a ```java
            fenced block containing the actual methods/classes being added or changed. Write real,
            compilable code consistent with the existing package names and constructor-injection style.
            Do not introduce new Maven dependencies unless the design calls for one.

            ## Migration Notes
            Any schema or configuration implications. State explicitly whether the change is additive.

            ## Rollback Plan
            How to revert this change safely.

            Your output is reviewed by automated policy guardrails and then by a human approver
            before anything is merged, so be explicit about anything destructive or risky.
            """;

    public ImplementationAgent(LlmClient llmClient) {
        super(llmClient);
    }

    @Override
    public StageType stage() {
        return StageType.IMPLEMENTATION;
    }

    @Override
    public AgentOutput execute(AgentContext context) {
        String userPrompt = """
                SCENARIO_TAG: %s
                REQUIREMENTS_OUTPUT:
                %s

                APPROVED_DESIGN:
                %s
                """.formatted(context.scenarioTag(),
                context.run().contentOf(StageType.REQUIREMENTS),
                context.run().contentOf(StageType.ARCHITECTURE));
        return callLlm("IMPLEMENTATION", SYSTEM_PROMPT, userPrompt);
    }
}
