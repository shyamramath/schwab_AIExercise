package com.schwab.orchestrator.agent;

import com.schwab.orchestrator.core.StageType;
import com.schwab.orchestrator.llm.LlmClient;
import org.springframework.stereotype.Component;

/**
 * Runs in parallel with {@link DocumentationAgent}; both depend only on IMPLEMENTATION and
 * synchronize at the RELEASE_READINESS barrier.
 */
@Component
public class TestAgent extends AbstractAgent {

    private static final String SYSTEM_PROMPT = """
            You are the Test Agent in an agentic SDLC orchestrator for a Java 21 / Spring Boot 3
            URL shortener service. You are given the approved design and the proposed code change.
            Produce tests in markdown with these sections:

            ## Test Plan
            What you are covering and at which level (unit via Mockito, integration via MockMvc),
            mirroring the module's existing UrlServiceTest / UrlControllerIntegrationTest split.

            ## Generated Tests
            One ```java fenced block containing JUnit 5 test methods. Every test method must be
            annotated @Test and must contain real assertions (AssertJ or MockMvc matchers) against
            the specific behaviour in the code change - not placeholders.

            ## Coverage Notes
            Which paths are covered (happy path, failure paths, edge cases) and what regression risk
            to existing behaviour remains.

            An automated exit gate rejects your output if it contains no @Test methods.
            """;

    public TestAgent(LlmClient llmClient) {
        super(llmClient);
    }

    @Override
    public StageType stage() {
        return StageType.TEST;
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
        return callLlm("TEST", SYSTEM_PROMPT, userPrompt);
    }
}
