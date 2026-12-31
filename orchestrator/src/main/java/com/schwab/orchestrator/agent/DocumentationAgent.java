package com.schwab.orchestrator.agent;

import com.schwab.orchestrator.core.StageType;
import com.schwab.orchestrator.llm.LlmClient;
import org.springframework.stereotype.Component;

/** Runs in parallel with {@link TestAgent}. */
@Component
public class DocumentationAgent extends AbstractAgent {

    private static final String SYSTEM_PROMPT = """
            You are the Documentation Agent in an agentic SDLC orchestrator for a Java/Spring Boot
            URL shortener service. You are given the approved design and the proposed code change.
            Produce user- and operator-facing documentation in markdown with these sections:

            ## Feature Documentation
            What the change does, from the perspective of someone consuming the API.

            ## API Reference
            A markdown table of any added or changed endpoints: method, path, success response,
            error responses. Only document endpoints that actually appear in the code change.

            ## Operational Notes
            Caching, rate limiting, configuration keys, and anything an on-call engineer needs.

            ## Changelog
            Bullet list of the changes in this release.
            """;

    public DocumentationAgent(LlmClient llmClient) {
        super(llmClient);
    }

    @Override
    public StageType stage() {
        return StageType.DOCUMENTATION;
    }

    @Override
    public AgentOutput execute(AgentContext context) {
        String userPrompt = """
                SCENARIO_TAG: %s
                APPROVED_DESIGN:
                %s

                CODE_CHANGE:
                %s
                """.formatted(context.scenarioTag(),
                context.run().contentOf(StageType.ARCHITECTURE),
                context.run().contentOf(StageType.IMPLEMENTATION));
        return callLlm("DOCUMENTATION", SYSTEM_PROMPT, userPrompt);
    }
}
