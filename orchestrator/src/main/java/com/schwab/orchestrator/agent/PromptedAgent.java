package com.schwab.orchestrator.agent;

import com.schwab.orchestrator.config.OrchestratorProperties;
import com.schwab.orchestrator.core.StageType;
import com.schwab.orchestrator.llm.LlmClient;
import com.schwab.orchestrator.prompt.PromptLibrary;
import com.schwab.orchestrator.skill.SkillLibrary;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The only agent implementation the pipeline needs. Everything that distinguishes one stage from
 * another - its role instructions, which upstream artifacts it is shown, what it is asked to
 * produce - lives in {@code prompts/<stage>.system.md} and {@code prompts/<stage>.user.md}, not in
 * Java. Adding a stage to the pipeline means adding an enum constant, a DAG node, and two markdown
 * files.
 *
 * <p>A stage that genuinely needs bespoke code can still register its own {@link Agent} bean;
 * {@link AgentCatalog} prefers it over this generic one.
 */
public class PromptedAgent implements Agent {

    private final StageType stage;
    private final LlmClient llmClient;
    private final PromptLibrary prompts;
    private final SkillLibrary skills;
    private final OrchestratorProperties properties;

    public PromptedAgent(StageType stage, LlmClient llmClient, PromptLibrary prompts, SkillLibrary skills,
                          OrchestratorProperties properties) {
        this.stage = stage;
        this.llmClient = llmClient;
        this.prompts = prompts;
        this.skills = skills;
        this.properties = properties;
    }

    /** {@code RELEASE_READINESS} becomes {@code release-readiness}, matching the prompt filenames. */
    public static String slugFor(StageType stage) {
        return stage.name().toLowerCase().replace('_', '-');
    }

    public static String systemPromptName(StageType stage) {
        return "prompts/" + slugFor(stage) + ".system";
    }

    public static String userPromptName(StageType stage) {
        return "prompts/" + slugFor(stage) + ".user";
    }

    @Override
    public StageType stage() {
        return stage;
    }

    @Override
    public AgentOutput execute(AgentContext context) {
        Map<String, Supplier<String>> values = placeholders(context);
        // The role tag lets a deterministic client key its response on the calling stage without
        // the stage knowing whether it is talking to a live model or the offline fallback.
        String systemPrompt = "AGENT_ROLE: " + stage + "\n"
                + prompts.render(systemPromptName(stage), values);
        String userPrompt = prompts.render(userPromptName(stage), values);

        String content = llmClient.complete(systemPrompt, userPrompt);
        return new AgentOutput(content, llmClient.mode());
    }

    /**
     * Every value a prompt may reference. Suppliers are lazy on purpose: only the stages whose
     * template mentions {@code repoSummary} pay for reading the source tree.
     */
    private Map<String, Supplier<String>> placeholders(AgentContext context) {
        Map<String, Supplier<String>> values = new HashMap<>();
        values.put("systemContext", () -> prompts.load("prompts/system-context"));
        values.put("skills", () -> skills.forStage(stage));
        values.put("runId", context::runId);
        values.put("scenarioTag", context::scenarioTag);
        values.put("featureRequest", () -> context.run().featureRequest());
        values.put("answeredQuestions", () -> context.run().answeredQuestionsBlock());
        values.put("reviewerFeedback", () -> context.run().reviewerFeedbackBlock(stage));
        values.put("sourceRoot", properties::sourceRoot);
        values.put("existingTests", () -> RepoSummarizer.summarizeTests(
                context.repoRootDir(), properties.testSourceRoot()));
        values.put("testSourceRoot", properties::testSourceRoot);
        values.put("repoSummary", () -> RepoSummarizer.summarize(
                context.repoRootDir(),
                properties.sourceRoot(),
                properties.basePackagePath(),
                properties.focusFilesFor(context.scenarioTag())));

        for (StageType upstream : StageType.values()) {
            values.put("stage." + upstream.name(), () -> {
                String content = context.run().contentOf(upstream);
                return content == null ? "(this stage has not produced output yet)" : content;
            });
        }
        return values;
    }
}
