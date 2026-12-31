package com.schwab.orchestrator.skill;

import com.schwab.orchestrator.agent.PromptedAgent;
import com.schwab.orchestrator.core.StageType;
import com.schwab.orchestrator.prompt.PromptLibrary;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The standards are only worth having if they actually reach the agent that has to follow them,
 * so these assert the wiring from configuration through to the rendered prompt.
 */
@SpringBootTest
class SkillLibraryTest {

    @Autowired
    private SkillLibrary skills;

    @Autowired
    private PromptLibrary prompts;

    @Test
    void eachStageGetsTheStandardsThatApplyToIt() {
        assertThat(skills.skillNamesFor(StageType.IMPLEMENTATION))
                .contains("coding-standards", "java-spring-boot", "security");
        assertThat(skills.skillNamesFor(StageType.TEST)).contains("testing-standards");
        assertThat(skills.skillNamesFor(StageType.DOCUMENTATION)).contains("documentation-standards");
    }

    @Test
    void aStageDoesNotGetAnotherStagesStandards() {
        // The implementation stage has no business being handed documentation style rules.
        assertThat(skills.skillNamesFor(StageType.IMPLEMENTATION)).doesNotContain("documentation-standards");
        assertThat(skills.skillNamesFor(StageType.DOCUMENTATION)).doesNotContain("coding-standards");
        // Requirements produces no code, so it carries no coding standards at all.
        assertThat(skills.skillNamesFor(StageType.REQUIREMENTS)).isEmpty();
    }

    @Test
    void forStage_composesTheConfiguredSkillsInOrder() {
        String implementationSkills = skills.forStage(StageType.IMPLEMENTATION);

        assertThat(implementationSkills)
                .contains("# Skill: Java 21 / Spring Boot 3")
                .contains("# Skill: Coding standards")
                .contains("# Skill: Security")
                // concrete, checkable guidance rather than platitudes
                .contains("Constructor injection only")
                .contains("DTOs and value objects are `record`s");

        assertThat(implementationSkills.indexOf("# Skill: Java 21 / Spring Boot 3"))
                .isLessThan(implementationSkills.indexOf("# Skill: Coding standards"));
    }

    @Test
    void forStage_saysSoWhenAStageHasNoStandards() {
        assertThat(skills.forStage(StageType.REQUIREMENTS)).contains("no engineering standards");
    }

    @Test
    void theStandardsReachTheRenderedPrompt() {
        // The placeholder must be present in the prompt, or the standards never leave the library.
        assertThat(prompts.placeholdersIn(PromptedAgent.systemPromptName(StageType.IMPLEMENTATION)))
                .contains("skills");
        assertThat(prompts.placeholdersIn(PromptedAgent.systemPromptName(StageType.TEST)))
                .contains("skills");
    }

    @Test
    void enforcedStandardsPointAtTheGateThatEnforcesThem() {
        // A standard claiming to be enforced must name the mechanism, so a reader can verify it.
        String standards = skills.forStage(StageType.IMPLEMENTATION);

        assertThat(standards).contains("**Enforced**");
        assertThat(standards).contains("no-secrets-in-output");
        assertThat(standards).contains("dependency-allowlist");
        assertThat(standards).contains("no-destructive-schema-change-without-approval");
    }
}
