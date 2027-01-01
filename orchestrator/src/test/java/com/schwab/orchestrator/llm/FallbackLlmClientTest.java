package com.schwab.orchestrator.llm;

import com.schwab.orchestrator.config.OrchestratorProperties;
import com.schwab.orchestrator.prompt.PromptLibrary;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * What this client decides is whether a failed model call becomes templated output or an error. Get
 * it wrong in the permissive direction and a misconfigured deployment produces runs that pass every
 * gate, return GO, and contain nothing a model wrote - with the only evidence buried in an audit
 * payload. These pin that boundary.
 */
class FallbackLlmClientTest {

    private static TemplateLlmClient templateClient() {
        return new TemplateLlmClient(new PromptLibrary(OrchestratorProperties.defaults()));
    }

    private static LlmClient failingWith(LlmCallException failure, AtomicInteger calls) {
        return new LlmClient() {
            @Override
            public String complete(String systemPrompt, String userPrompt) {
                calls.incrementAndGet();
                throw failure;
            }

            @Override
            public String mode() {
                return "claude-live(test-model)";
            }
        };
    }

    @Test
    void complete_fallsBackWhenTheFailureIsTransient() {
        AtomicInteger calls = new AtomicInteger();
        FallbackLlmClient client = new FallbackLlmClient(
                failingWith(new LlmCallException("Claude API returned HTTP 529: overloaded", true), calls),
                templateClient());

        String output = client.complete("AGENT_ROLE: TEST\nbody", "SCENARIO_TAG: greenfield\n");

        assertThat(output).contains("@Test");
        assertThat(calls).hasValue(1);
        assertThat(client.mode()).startsWith("template-deterministic").contains("overloaded");
    }

    @Test
    void complete_propagatesAnAuthenticationFailureRatherThanDegrading() {
        AtomicInteger calls = new AtomicInteger();
        FallbackLlmClient client = new FallbackLlmClient(
                failingWith(new LlmCallException("Claude API returned HTTP 401: invalid x-api-key", false),
                        calls),
                templateClient());

        assertThatThrownBy(() -> client.complete("AGENT_ROLE: TEST\nbody", ""))
                .isInstanceOf(LlmCallException.class)
                .hasMessageContaining("401");
    }

    @Test
    void complete_propagatesARetiredModelRatherThanDegrading() {
        // The exact failure this repository shipped with: a hardcoded model name that had retired.
        AtomicInteger calls = new AtomicInteger();
        FallbackLlmClient client = new FallbackLlmClient(
                failingWith(new LlmCallException(
                        "Claude API returned HTTP 404: model claude-sonnet-4-5 was retired", false), calls),
                templateClient());

        assertThatThrownBy(() -> client.complete("AGENT_ROLE: IMPLEMENTATION\nbody", ""))
                .isInstanceOf(LlmCallException.class)
                .hasMessageContaining("retired");
    }

    @Test
    void complete_reportsTheLiveModelWhenThePrimarySucceeds() {
        LlmClient working = new LlmClient() {
            @Override
            public String complete(String systemPrompt, String userPrompt) {
                return "## Output\nfrom the live model";
            }

            @Override
            public String mode() {
                return "claude-live(claude-sonnet-5)";
            }
        };
        FallbackLlmClient client = new FallbackLlmClient(working, templateClient());

        assertThat(client.complete("AGENT_ROLE: TEST\nbody", "")).contains("from the live model");
        // mode() is what the audit trail records, so it has to name the model that actually answered.
        assertThat(client.mode()).isEqualTo("claude-live(claude-sonnet-5)");
    }

    @Test
    void anLlmCallException_isTransientByDefault() {
        // The common case is a network blip, so the safe-to-work-around default is the right one -
        // but the status-code classifier must opt permanent failures out explicitly.
        assertThat(new LlmCallException("socket timeout").isTransient()).isTrue();
        assertThat(new LlmCallException("HTTP 404", false).isTransient()).isFalse();
    }
}
