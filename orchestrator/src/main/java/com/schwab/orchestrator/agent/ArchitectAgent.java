package com.schwab.orchestrator.agent;

import com.schwab.orchestrator.core.StageType;
import com.schwab.orchestrator.llm.LlmClient;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

@Component
public class ArchitectAgent extends AbstractAgent {

    private static final Map<String, List<String>> FOCUS_FILES_BY_SCENARIO = Map.of(
            "greenfield", List.of(
                    "controller/UrlController.java",
                    "service/UrlService.java",
                    "dto/CreateUrlRequest.java",
                    "dto/CreateUrlResponse.java"),
            "brownfield", List.of(
                    "service/AnalyticsService.java",
                    "service/RateLimiterService.java",
                    "dto/AnalyticsResponse.java",
                    "repository/ClickEventRepository.java"),
            "ambiguous", List.of(
                    "model/ShortUrl.java",
                    "service/UrlService.java",
                    "dto/CreateUrlRequest.java")
    );

    private static final String SYSTEM_PROMPT = """
            You are the Architect Agent in an agentic SDLC orchestrator for a Java/Spring Boot
            URL shortener service. You are given the normalized requirements and (for brownfield
            changes) a summary of the real, existing codebase. Produce a design document in
            markdown with these sections:

            ## Impacted Components
            Bullet list naming the actual classes/packages that will be added or changed, and why.
            If existing code is shown below, reference real class/method names from it - do not
            invent components that don't exist for a brownfield change.

            ## Design
            A short description of the approach: new/changed method signatures, data model
            changes, API surface changes.

            ## Risks & Trade-offs
            Bullet list of at least 2 real risks or trade-offs in this approach.

            ## Approval Note
            One sentence stating this design is ready for human sign-off before implementation.
            """;

    public ArchitectAgent(LlmClient llmClient) {
        super(llmClient);
    }

    @Override
    public StageType stage() {
        return StageType.ARCHITECTURE;
    }

    @Override
    public AgentOutput execute(AgentContext context) {
        List<String> focusFiles = FOCUS_FILES_BY_SCENARIO.getOrDefault(context.scenarioTag(), List.of());
        String repoSummary = RepoSummarizer.summarizeUrlShortenerModule(context.repoRootDir(), focusFiles);

        String userPrompt = """
                SCENARIO_TAG: %s
                REQUIREMENTS_OUTPUT:
                %s

                EXISTING_CODEBASE_SUMMARY:
                %s
                """.formatted(context.scenarioTag(), context.run().contentOf(StageType.REQUIREMENTS), repoSummary);
        return callLlm("ARCHITECTURE", SYSTEM_PROMPT, userPrompt);
    }
}
