package com.schwab.orchestrator.skill;

import com.schwab.orchestrator.config.OrchestratorProperties;
import com.schwab.orchestrator.core.StageType;
import com.schwab.orchestrator.prompt.PromptLibrary;
import com.schwab.orchestrator.prompt.PromptNotFoundException;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Composes the engineering standards a stage must follow. A skill is a markdown file under
 * {@code skills/} holding one concern's guidelines - framework conventions, coding standards,
 * testing standards - and {@code orchestrator.skills.<STAGE>} says which apply to which stage.
 *
 * <p>Keeping them separate from the stage prompts matters for two reasons. They are composable:
 * the implementation stage needs coding standards, the test stage needs testing standards, and
 * neither should carry the other's rules. And they are portable: a different project reuses the
 * same {@code java-spring-boot.md} while replacing {@code system-context.md} entirely.
 *
 * <p>Guidelines are instructions to an agent, not enforcement. Where a standard is actually
 * enforced - secrets, destructive schema changes, unvetted dependencies, output that yields no
 * files - it is a policy rule or an exit gate, and the skill says so.
 */
@Component
public class SkillLibrary {

    private static final Logger log = LoggerFactory.getLogger(SkillLibrary.class);

    private final PromptLibrary prompts;
    private final OrchestratorProperties properties;

    public SkillLibrary(PromptLibrary prompts, OrchestratorProperties properties) {
        this.prompts = prompts;
        this.properties = properties;
    }

    /** A configured skill with no file behind it is a startup error, not a silently missing standard. */
    @PostConstruct
    void verifyConfiguredSkillsExist() {
        List<String> missing = new ArrayList<>();
        for (StageType stage : StageType.values()) {
            for (String skill : properties.skillsFor(stage.name())) {
                if (!prompts.exists(path(skill))) {
                    missing.add(stage + " -> " + path(skill) + ".md");
                }
            }
        }
        if (!missing.isEmpty()) {
            throw new PromptNotFoundException(String.join(", ", missing), properties.promptDir());
        }
        log.info("Skill library verified for {} stage(s)", StageType.values().length);
    }

    /** The guidelines for one stage, concatenated in configured order, ready to embed in a prompt. */
    public String forStage(StageType stage) {
        List<String> skills = properties.skillsFor(stage.name());
        if (skills.isEmpty()) {
            return "(no engineering standards are configured for this stage)";
        }
        StringBuilder sb = new StringBuilder();
        for (String skill : skills) {
            sb.append(prompts.load(path(skill)).strip()).append("\n\n");
        }
        return sb.toString().strip();
    }

    public List<String> skillNamesFor(StageType stage) {
        return properties.skillsFor(stage.name());
    }

    private static String path(String skill) {
        return "skills/" + skill;
    }
}
