package com.schwab.orchestrator.llm;

import com.schwab.orchestrator.config.OrchestratorProperties;
import com.schwab.orchestrator.prompt.PromptLibrary;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class FallbackLlmClientTest {

    private static TemplateLlmClient templateClient() {
        return new TemplateLlmClient(new PromptLibrary(OrchestratorProperties.defaults()));
    }

    @Test
    void complete_fallsBackToTemplateClientWhenPrimaryFails() {
        LlmClient failing = new LlmClient() {
            @Override
            public String complete(String systemPrompt, String userPrompt) {
                throw new LlmCallException("Claude API returned HTTP 529: overloaded");
            }

            @Override
            public String mode() {
                return "claude-live";
            }
        };
        FallbackLlmClient client = new FallbackLlmClient(failing, templateClient());

        String output = client.complete("AGENT_ROLE: TEST\nbody", "SCENARIO_TAG: greenfield\n");

        assertThat(output).contains("@Test");
        assertThat(client.mode())
                .startsWith("template-deterministic")
                .contains("overloaded");
    }

    @Test
    void complete_reportsPrimaryModeWhenPrimarySucceeds() {
        LlmClient working = new LlmClient() {
            @Override
            public String complete(String systemPrompt, String userPrompt) {
                return "## Output\nfrom the live model";
            }

            @Override
            public String mode() {
                return "claude-live";
            }
        };
        FallbackLlmClient client = new FallbackLlmClient(working, templateClient());

        assertThat(client.complete("AGENT_ROLE: TEST\nbody", "")).contains("from the live model");
        assertThat(client.mode()).isEqualTo("claude-live");
    }
}
