package com.schwab.orchestrator.agent;

import com.schwab.orchestrator.config.OrchestratorProperties;
import com.schwab.orchestrator.core.DagDefinition;
import com.schwab.orchestrator.core.StageNode;
import com.schwab.orchestrator.core.StageType;
import com.schwab.orchestrator.llm.LlmClient;
import com.schwab.orchestrator.prompt.PromptLibrary;
import com.schwab.orchestrator.skill.SkillLibrary;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Resolves the agent for each stage in the pipeline. Every stage gets a {@link PromptedAgent}
 * driven by its markdown prompts, unless a bespoke {@link Agent} bean is registered for that stage,
 * in which case the bespoke one wins.
 *
 * <p>Construction fails if a pipeline stage has no prompts and no bespoke agent - a missing prompt
 * file is a startup error rather than a run that dies halfway through its first dispatch.
 */
@Component
public class AgentCatalog {

    private static final Logger log = LoggerFactory.getLogger(AgentCatalog.class);

    /** Every user prompt must show the stage what a human has already answered. */
    private static final String REQUIRED_USER_PLACEHOLDER = "answeredQuestions";

    private final Map<StageType, Agent> byStage = new EnumMap<>(StageType.class);

    public AgentCatalog(LlmClient llmClient, PromptLibrary prompts, SkillLibrary skills,
                         OrchestratorProperties properties, List<Agent> bespokeAgents) {
        Map<StageType, Agent> bespoke = new EnumMap<>(StageType.class);
        bespokeAgents.forEach(agent -> bespoke.put(agent.stage(), agent));

        for (StageNode node : DagDefinition.defaultPipeline()) {
            StageType stage = node.type();
            Agent bespokeAgent = bespoke.get(stage);
            if (bespokeAgent != null) {
                log.info("Stage {} is handled by bespoke agent {}", stage,
                        bespokeAgent.getClass().getSimpleName());
                byStage.put(stage, bespokeAgent);
                continue;
            }
            requirePrompts(prompts, stage);
            byStage.put(stage, new PromptedAgent(stage, llmClient, prompts, skills, properties));
        }
    }

    private static void requirePrompts(PromptLibrary prompts, StageType stage) {
        String systemPrompt = PromptedAgent.systemPromptName(stage);
        String userPrompt = PromptedAgent.userPromptName(stage);
        if (!prompts.exists(systemPrompt) || !prompts.exists(userPrompt)) {
            throw new IllegalStateException("Stage " + stage + " has no agent: expected prompts '"
                    + systemPrompt + ".md' and '" + userPrompt + ".md', or a bespoke Agent bean");
        }
        if (!prompts.placeholdersIn(userPrompt).contains(REQUIRED_USER_PLACEHOLDER)) {
            throw new IllegalStateException("Prompt '" + userPrompt + ".md' must reference {{"
                    + REQUIRED_USER_PLACEHOLDER + "}} so this stage cannot work from an assumption a "
                    + "human has already answered");
        }
    }

    public Agent forStage(StageType stage) {
        Agent agent = byStage.get(stage);
        if (agent == null) {
            throw new IllegalStateException("No agent is registered for stage " + stage);
        }
        return agent;
    }

    public Set<StageType> stages() {
        return Set.copyOf(byStage.keySet());
    }
}
