package com.schwab.orchestrator.llm;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Runs against a local stub of the Messages API rather than mocking the HTTP client, so the request
 * this actually puts on the wire - and how it reads each kind of response - is what gets asserted.
 */
class ClaudeLlmClientTest {

    private HttpServer server;
    private String url;
    private final AtomicReference<String> lastRequestBody = new AtomicReference<>();
    private volatile int responseStatus = 200;
    private volatile String responseBody = "";

    @BeforeEach
    void startStub() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/messages", exchange -> {
            lastRequestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] payload = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(responseStatus, payload.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(payload);
            }
        });
        server.start();
        url = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/messages";
    }

    @AfterEach
    void stopStub() {
        server.stop(0);
    }

    private ClaudeLlmClient client() {
        return new ClaudeLlmClient("test-key", "claude-sonnet-5", 16384, url);
    }

    @Test
    void complete_sendsTheConfiguredModelAndTokenCeiling() {
        responseBody = """
                {"content":[{"type":"text","text":"the answer"}],"stop_reason":"end_turn"}""";

        String result = client().complete("system instructions", "user prompt");

        assertThat(result).isEqualTo("the answer");
        assertThat(lastRequestBody.get())
                .contains("\"model\":\"claude-sonnet-5\"")
                .contains("\"max_tokens\":16384")
                .contains("\"system\":\"system instructions\"")
                .contains("\"content\":\"user prompt\"");
    }

    @Test
    void complete_concatenatesEveryTextBlock() {
        responseBody = """
                {"content":[{"type":"text","text":"part one "},
                            {"type":"thinking","thinking":"ignored"},
                            {"type":"text","text":"part two"}],"stop_reason":"end_turn"}""";

        assertThat(client().complete("s", "u")).isEqualTo("part one part two");
    }

    @Test
    void complete_treatsRateLimitingAsTransient() {
        responseStatus = 429;
        responseBody = """
                {"error":{"type":"rate_limit_error","message":"slow down"}}""";

        assertThatThrownBy(() -> client().complete("s", "u"))
                .isInstanceOfSatisfying(LlmCallException.class,
                        e -> assertThat(e.isTransient()).isTrue());
    }

    @Test
    void complete_treatsServerErrorsAsTransient() {
        responseStatus = 529;
        responseBody = """
                {"error":{"type":"overloaded_error","message":"overloaded"}}""";

        assertThatThrownBy(() -> client().complete("s", "u"))
                .isInstanceOfSatisfying(LlmCallException.class,
                        e -> assertThat(e.isTransient()).isTrue());
    }

    @Test
    void complete_treatsAnInvalidKeyAsPermanent() {
        responseStatus = 401;
        responseBody = """
                {"error":{"type":"authentication_error","message":"invalid x-api-key"}}""";

        assertThatThrownBy(() -> client().complete("s", "u"))
                .isInstanceOfSatisfying(LlmCallException.class, e -> {
                    assertThat(e.isTransient()).isFalse();
                    assertThat(e).hasMessageContaining("invalid x-api-key");
                });
    }

    @Test
    void complete_treatsARetiredModelAsPermanent() {
        responseStatus = 404;
        responseBody = """
                {"error":{"type":"not_found_error","message":"model: claude-sonnet-4-5 was not found. \
                It was retired on 2026-11-30."}}""";

        assertThatThrownBy(() -> client().complete("s", "u"))
                .isInstanceOfSatisfying(LlmCallException.class, e -> {
                    assertThat(e.isTransient()).isFalse();
                    assertThat(e).hasMessageContaining("retired");
                });
    }

    @Test
    void complete_rejectsAResponseWithNoTextContent() {
        responseBody = """
                {"content":[],"stop_reason":"end_turn"}""";

        assertThatThrownBy(() -> client().complete("s", "u"))
                .isInstanceOf(LlmCallException.class)
                .hasMessageContaining("no text content");
    }

    @Test
    void complete_stillReturnsTruncatedOutputSoTheGateCanJudgeIt() {
        // Truncation is warned about, not thrown on: the exit gate decides whether what arrived is
        // usable, and a partial design may still be.
        responseBody = """
                {"content":[{"type":"text","text":"### FILE: A.java\\n```java\\nclass A {"}],
                 "stop_reason":"max_tokens"}""";

        assertThat(client().complete("s", "u")).contains("class A {");
    }

    @Test
    void mode_namesTheModelSoTheAuditTrailRecordsWhatAnswered() {
        assertThat(client().mode()).isEqualTo("claude-live(claude-sonnet-5)");
    }
}
