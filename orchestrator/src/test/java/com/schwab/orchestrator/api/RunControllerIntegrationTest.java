package com.schwab.orchestrator.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:api-test;DB_CLOSE_DELAY=-1")
class RunControllerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void fullLifecycle_startApproveTwiceThenReadArtifactsAuditAndMetrics() throws Exception {
        String runId = startRun("brownfield",
                "Expose per-day click counts for each short link so marketing can see trends.");

        // The run halts at the design gate with a pending approval surfaced to the operator.
        mockMvc.perform(get("/api/runs/{runId}", runId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("BLOCKED_ON_APPROVAL"))
                .andExpect(jsonPath("$.pendingApprovals[0].stage").value("ARCHITECTURE"))
                .andExpect(jsonPath("$.pendingApprovals[0].outputHash").isNotEmpty());

        approve(runId, "ARCHITECTURE", true, "staff-engineer", "Design matches the existing layering.");

        mockMvc.perform(get("/api/runs/{runId}", runId))
                .andExpect(jsonPath("$.pendingApprovals[0].stage").value("IMPLEMENTATION"));

        mockMvc.perform(post("/api/runs/{runId}/approvals", runId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new ApprovalDecisionRequest(
                                com.schwab.orchestrator.core.StageType.IMPLEMENTATION, true, "tech-lead",
                                "Additive change, rollback plan documented."))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PASSED"))
                .andExpect(jsonPath("$.pendingApprovals").isEmpty());

        // Stage artifacts are retrievable individually...
        mockMvc.perform(get("/api/runs/{runId}/stages/{stage}", runId, "RELEASE_READINESS"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PASSED"))
                .andExpect(jsonPath("$.output").value(org.hamcrest.Matchers.containsString("GO")));

        // ...the audit trail records the human decisions...
        mockMvc.perform(get("/api/runs/{runId}/audit", runId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].eventType").value("RUN_STARTED"))
                .andExpect(jsonPath("$[*].eventType", hasItem("APPROVAL_GRANTED")))
                .andExpect(jsonPath("$[*].eventType", hasItem("RUN_COMPLETED")));

        // ...and metrics are derived from it.
        mockMvc.perform(get("/api/runs/{runId}/metrics", runId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PASSED"))
                .andExpect(jsonPath("$.approvalsGranted").value(2))
                .andExpect(jsonPath("$.stagesPassed").value(6))
                .andExpect(jsonPath("$.stages.TEST.status").value("PASSED"));

        mockMvc.perform(get("/api/runs/metrics/summary"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalRuns", greaterThan(0)));
    }

    @Test
    void getRun_omitsStageOutputUnlessExplicitlyRequested() throws Exception {
        String runId = startRun("greenfield", "Allow callers to supply their own short alias.");

        mockMvc.perform(get("/api/runs/{runId}", runId))
                .andExpect(jsonPath("$.stages[0].output").doesNotExist());

        mockMvc.perform(get("/api/runs/{runId}", runId).param("includeOutput", "true"))
                .andExpect(jsonPath("$.stages[0].output").isNotEmpty());
    }

    @Test
    void startRun_rejectsAnUnknownScenarioTag() throws Exception {
        mockMvc.perform(post("/api/runs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new StartRunRequest("whatever", "Do something useful."))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Invalid request"))
                .andExpect(jsonPath("$.detail").value(
                        org.hamcrest.Matchers.containsString("greenfield")));
    }

    @Test
    void startRun_rejectsAnEmptyFeatureRequest() throws Exception {
        mockMvc.perform(post("/api/runs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new StartRunRequest("greenfield", "  "))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void getRun_returnsNotFoundForAnUnknownRunId() throws Exception {
        mockMvc.perform(get("/api/runs/{runId}", "run-does-not-exist"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.title").value("Run not found"));
    }

    @Test
    void approve_returnsConflictWhenTheStageIsNotAwaitingApproval() throws Exception {
        String runId = startRun("greenfield", "Add link expiry support.");

        mockMvc.perform(post("/api/runs/{runId}/approvals", runId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new ApprovalDecisionRequest(
                                com.schwab.orchestrator.core.StageType.TEST, true, "qa", null))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(
                        org.hamcrest.Matchers.containsString("not awaiting approval")));
    }

    @Test
    void rejectingTheDesign_reopensApprovalForTheNextRevision() throws Exception {
        String runId = startRun("brownfield", "Report click counts per link, broken down by day.");

        approve(runId, "ARCHITECTURE", false, "staff-engineer", "Scope the expiry semantics first.");

        mockMvc.perform(get("/api/runs/{runId}", runId))
                .andExpect(jsonPath("$.status").value("BLOCKED_ON_APPROVAL"))
                .andExpect(jsonPath("$.pendingApprovals[0].stage").value("ARCHITECTURE"))
                .andExpect(jsonPath("$.pendingApprovals[0].revision").value(1))
                .andExpect(jsonPath("$.stages[?(@.stage == 'ARCHITECTURE')].status",
                        not(hasItem("PASSED"))));

        mockMvc.perform(get("/api/runs/{runId}/audit", runId))
                .andExpect(jsonPath("$[*].eventType", hasItem("APPROVAL_REJECTED")))
                .andExpect(jsonPath("$[*].eventType", hasItem("STAGE_ROLLED_BACK")));
    }

    @Test
    void listRuns_returnsEveryRunStarted() throws Exception {
        startRun("greenfield", "Add a health endpoint for the shortener.");

        mockMvc.perform(get("/api/runs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()", greaterThan(0)))
                .andExpect(jsonPath("$[0].runId").isNotEmpty());
    }

    private String startRun(String scenarioTag, String featureRequest) throws Exception {
        String response = mockMvc.perform(post("/api/runs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new StartRunRequest(scenarioTag, featureRequest))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.runId").isNotEmpty())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(response).get("runId").asText();
    }

    private void approve(String runId, String stage, boolean approved, String approver, String comment)
            throws Exception {
        mockMvc.perform(post("/api/runs/{runId}/approvals", runId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new ApprovalDecisionRequest(
                                com.schwab.orchestrator.core.StageType.valueOf(stage), approved, approver,
                                comment))))
                .andExpect(status().isOk());
    }
}
