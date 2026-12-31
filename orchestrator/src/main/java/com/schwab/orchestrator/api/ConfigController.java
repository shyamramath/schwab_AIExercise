package com.schwab.orchestrator.api;

import com.schwab.orchestrator.agent.AgentCatalog;
import com.schwab.orchestrator.agent.PromptedAgent;
import com.schwab.orchestrator.config.OrchestratorProperties;
import com.schwab.orchestrator.core.StageType;
import com.schwab.orchestrator.prompt.PromptLibrary;
import com.schwab.orchestrator.skill.SkillLibrary;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Lets an operator see exactly what each stage is instructed to do before running anything. The
 * prompts and standards are the behaviour of this system as much as the code is, so they have to
 * be inspectable without reading the jar.
 */
@RestController
@RequestMapping("/api/config")
public class ConfigController {

    private final PromptLibrary prompts;
    private final SkillLibrary skills;
    private final AgentCatalog agentCatalog;
    private final OrchestratorProperties properties;

    public ConfigController(PromptLibrary prompts, SkillLibrary skills, AgentCatalog agentCatalog,
                             OrchestratorProperties properties) {
        this.prompts = prompts;
        this.skills = skills;
        this.agentCatalog = agentCatalog;
        this.properties = properties;
    }

    /** What is configured for every stage: its agent, its standards, and its prompt placeholders. */
    @GetMapping("/stages")
    public List<StageConfigResponse> stages() {
        return java.util.Arrays.stream(StageType.values())
                .map(stage -> new StageConfigResponse(
                        stage,
                        agentCatalog.forStage(stage).getClass().getSimpleName(),
                        skills.skillNamesFor(stage),
                        PromptedAgent.systemPromptName(stage) + ".md",
                        PromptedAgent.userPromptName(stage) + ".md",
                        List.copyOf(prompts.placeholdersIn(PromptedAgent.userPromptName(stage)))))
                .toList();
    }

    /**
     * The fully rendered system prompt for a stage - the standards included. Only run-independent
     * placeholders appear in a system prompt, so this is exactly what the agent will be sent.
     */
    @GetMapping("/stages/{stage}/system-prompt")
    public RenderedPromptResponse systemPrompt(@PathVariable StageType stage) {
        Map<String, Supplier<String>> values = Map.of(
                "systemContext", () -> prompts.load("prompts/system-context"),
                "skills", () -> skills.forStage(stage));
        String rendered = prompts.render(PromptedAgent.systemPromptName(stage), values);
        return new RenderedPromptResponse(stage, skills.skillNamesFor(stage), rendered.length(), rendered);
    }

    /** The target-system settings that make this deployment project-specific. */
    @GetMapping("/target")
    public TargetConfigResponse target() {
        return new TargetConfigResponse(properties.repoRoot(), properties.sourceRoot(),
                properties.basePackagePath(), properties.focusFiles(),
                properties.promptDir() == null || properties.promptDir().isBlank()
                        ? "(classpath defaults only)" : properties.promptDir());
    }

    public record StageConfigResponse(StageType stage, String agent, List<String> skills,
                                       String systemPrompt, String userPrompt,
                                       List<String> userPromptPlaceholders) {
    }

    public record RenderedPromptResponse(StageType stage, List<String> skills, int characters,
                                          String prompt) {
    }

    public record TargetConfigResponse(String repoRoot, String sourceRoot, String basePackagePath,
                                        Map<String, List<String>> focusFiles, String promptDir) {
    }
}
