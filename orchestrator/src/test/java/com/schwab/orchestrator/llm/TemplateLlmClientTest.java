package com.schwab.orchestrator.llm;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TemplateLlmClientTest {

    private final TemplateLlmClient client = new TemplateLlmClient();

    @Test
    void complete_routesOnAgentRoleAndProducesGateSatisfyingOutput() {
        assertThat(client.complete("AGENT_ROLE: TEST\nbody", "SCENARIO_TAG: greenfield\n"))
                .contains("@Test")
                .contains("## Generated Tests");
        assertThat(client.complete("AGENT_ROLE: RELEASE_READINESS\nbody", "SCENARIO_TAG: greenfield\n"))
                .contains("GO")
                .contains("## Verdict");
        assertThat(client.complete("AGENT_ROLE: ARCHITECTURE\nbody", "SCENARIO_TAG: brownfield\n"))
                .contains("## Impacted Components")
                .contains("## Risks & Trade-offs");
    }

    @Test
    void complete_splicesScenarioAndFeatureRequestIntoRequirements() {
        String output = client.complete("AGENT_ROLE: REQUIREMENTS\nbody",
                "SCENARIO_TAG: ambiguous\nFEATURE_REQUEST:\nMake links expire sensibly\n");

        assertThat(output)
                .contains("ambiguous")
                .contains("Make links expire sensibly")
                .contains("## Acceptance Criteria");
    }

    @Test
    void complete_isDeterministicForTheSamePrompt() {
        String first = client.complete("AGENT_ROLE: DOCUMENTATION\nbody", "SCENARIO_TAG: greenfield\n");
        String second = client.complete("AGENT_ROLE: DOCUMENTATION\nbody", "SCENARIO_TAG: greenfield\n");

        assertThat(first).isEqualTo(second);
    }

    @Test
    void complete_reportsUnknownRoleRatherThanThrowing() {
        assertThat(client.complete("AGENT_ROLE: SOMETHING_ELSE\nbody", "")).contains("SOMETHING_ELSE");
    }
}
