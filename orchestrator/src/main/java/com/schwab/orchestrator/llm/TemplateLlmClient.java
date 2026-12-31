package com.schwab.orchestrator.llm;

import com.schwab.orchestrator.prompt.PromptLibrary;

import java.util.Map;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic, offline stand-in for the model. It keys its response on the {@code AGENT_ROLE} tag
 * every system prompt carries, loads {@code templates/<stage>.md}, and splices in the scenario and
 * feature request so the output is specific to the run rather than a fixed string.
 *
 * <p>Like the prompts, the canned responses are markdown rather than Java literals - the client
 * knows how to find and render a template, not what any of them say.
 *
 * <p>Its purpose is twofold: the whole pipeline (gates, policies, clarifications, approvals,
 * retries, rollback, metrics) stays demonstrable and testable without network access or an API key,
 * and a transient API failure mid-run degrades instead of aborting the run.
 */
public class TemplateLlmClient implements LlmClient {

    private static final Pattern ROLE_PATTERN = Pattern.compile("^AGENT_ROLE:\\s*(\\w+)", Pattern.MULTILINE);
    private static final Pattern SCENARIO_PATTERN = Pattern.compile("^SCENARIO_TAG:\\s*(.+)$", Pattern.MULTILINE);
    private static final Pattern FEATURE_PATTERN = Pattern.compile(
            "FEATURE_REQUEST:\\s*\\n(.+?)(?:\\n[A-Z_]+:|\\z)", Pattern.DOTALL);

    private final PromptLibrary prompts;

    public TemplateLlmClient(PromptLibrary prompts) {
        this.prompts = prompts;
    }

    @Override
    public String complete(String systemPrompt, String userPrompt) {
        String role = extract(ROLE_PATTERN, systemPrompt, "REQUIREMENTS");
        String scenario = extract(SCENARIO_PATTERN, userPrompt, "unspecified").trim();
        String feature = extract(FEATURE_PATTERN, userPrompt, "(feature request not supplied)").trim();
        String slug = role.toLowerCase().replace('_', '-');

        String templateName = "templates/" + slug;
        if (!prompts.exists(templateName)) {
            return "## Output\nNo offline template is registered at '" + templateName
                    + ".md' for agent role '" + role + "'.";
        }

        Map<String, Supplier<String>> values = Map.of(
                "scenarioTag", () -> scenario,
                "featureRequest", () -> feature,
                "openQuestions", () -> openQuestions(slug, scenario));
        return prompts.render(templateName, values);
    }

    /**
     * Scenario-specific questions live in {@code templates/<stage>.open-questions.<scenario>.md};
     * a stage with no such file for the scenario asks nothing, which is the common case.
     */
    private String openQuestions(String slug, String scenario) {
        String name = "templates/" + slug + ".open-questions." + scenario;
        return prompts.exists(name) ? prompts.load(name).strip() : "NONE";
    }

    @Override
    public String mode() {
        return "template-deterministic";
    }

    private static String extract(Pattern pattern, String text, String fallback) {
        if (text == null) {
            return fallback;
        }
        Matcher matcher = pattern.matcher(text);
        return matcher.find() ? matcher.group(1) : fallback;
    }
}
