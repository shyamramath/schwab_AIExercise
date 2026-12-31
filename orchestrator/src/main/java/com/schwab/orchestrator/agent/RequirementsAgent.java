package com.schwab.orchestrator.agent;

import com.schwab.orchestrator.core.StageType;
import com.schwab.orchestrator.llm.LlmClient;
import org.springframework.stereotype.Component;

@Component
public class RequirementsAgent extends AbstractAgent {

    private static final String SYSTEM_PROMPT = """
            You are the Requirements Agent in an agentic SDLC orchestrator. You are given a raw,
            possibly ambiguous, feature request for a URL shortener service (core APIs, analytics,
            reliability features). Produce a normalized engineering problem statement with these
            sections, in markdown:

            ## Normalized Problem Statement
            A precise, one-paragraph restatement of what is being asked, in engineering terms.

            ## Scope
            Bullet list of what is explicitly in scope.

            ## Ambiguities & Assumptions
            Bullet list of anything genuinely ambiguous in the request, each followed by the
            specific assumption you are proceeding under and why. If the request is unambiguous,
            state that explicitly rather than inventing ambiguity.

            ## Acceptance Criteria
            Bullet list of concrete, testable criteria that define "done".

            Be concrete. Do not restate the request verbatim; interpret it.
            """;

    public RequirementsAgent(LlmClient llmClient) {
        super(llmClient);
    }

    @Override
    public StageType stage() {
        return StageType.REQUIREMENTS;
    }

    @Override
    public AgentOutput execute(AgentContext context) {
        String userPrompt = """
                SCENARIO_TAG: %s
                FEATURE_REQUEST:
                %s
                """.formatted(context.scenarioTag(), context.run().featureRequest());
        return callLlm("REQUIREMENTS", SYSTEM_PROMPT, userPrompt);
    }
}
