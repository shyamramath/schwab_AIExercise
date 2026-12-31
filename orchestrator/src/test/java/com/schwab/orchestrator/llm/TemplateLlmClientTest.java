package com.schwab.orchestrator.llm;

import com.schwab.orchestrator.config.OrchestratorProperties;
import com.schwab.orchestrator.prompt.PromptLibrary;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TemplateLlmClientTest {

    private final TemplateLlmClient client =
            new TemplateLlmClient(new PromptLibrary(OrchestratorProperties.defaults()));

    @Test
    void complete_routesOnAgentRoleToTheMatchingTemplateFile() {
        assertThat(client.complete("AGENT_ROLE: TEST\nbody", "SCENARIO_TAG: greenfield\n"))
                .contains("@Test")
                .contains("## Changed Files");
        assertThat(client.complete("AGENT_ROLE: RELEASE_READINESS\nbody", "SCENARIO_TAG: greenfield\n"))
                .contains("GO")
                .contains("## Verdict");
        assertThat(client.complete("AGENT_ROLE: ARCHITECTURE\nbody", "SCENARIO_TAG: brownfield\n"))
                .contains("## Impacted Components")
                .contains("## Risks & Trade-offs");
    }

    @Test
    void complete_splicesScenarioAndFeatureRequestIntoTheTemplate() {
        String output = client.complete("AGENT_ROLE: REQUIREMENTS\nbody",
                "SCENARIO_TAG: brownfield\nFEATURE_REQUEST:\nMake links expire sensibly\n");

        assertThat(output)
                .contains("brownfield")
                .contains("Make links expire sensibly")
                .contains("## Acceptance Criteria");
    }

    @Test
    void complete_asksTheScenarioSpecificQuestionsWhenATemplateDefinesThem() {
        String ambiguous = client.complete("AGENT_ROLE: REQUIREMENTS\nbody",
                "SCENARIO_TAG: ambiguous\nFEATURE_REQUEST:\nLinks should expire somehow\n");

        // templates/requirements.open-questions.ambiguous.md supplies these
        assertThat(ambiguous)
                .contains("- Q: Should expiry be an absolute timestamp")
                .contains("WHY:");
    }

    @Test
    void complete_asksNothingForAScenarioWithNoQuestionTemplate() {
        String greenfield = client.complete("AGENT_ROLE: REQUIREMENTS\nbody",
                "SCENARIO_TAG: greenfield\nFEATURE_REQUEST:\nAdd custom aliases\n");

        assertThat(greenfield).contains("## Open Questions\nNONE");
    }

    @Test
    void complete_isDeterministicForTheSamePrompt() {
        String first = client.complete("AGENT_ROLE: DOCUMENTATION\nbody", "SCENARIO_TAG: greenfield\n");
        String second = client.complete("AGENT_ROLE: DOCUMENTATION\nbody", "SCENARIO_TAG: greenfield\n");

        assertThat(first).isEqualTo(second);
    }

    @Test
    void complete_reportsAMissingTemplateRatherThanThrowing() {
        assertThat(client.complete("AGENT_ROLE: SOMETHING_ELSE\nbody", ""))
                .contains("No offline template is registered")
                .contains("templates/something-else.md");
    }
}
