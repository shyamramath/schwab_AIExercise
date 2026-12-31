package com.schwab.urlshortener.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class UrlControllerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void createRedirectAndFetchAnalytics_endToEnd() throws Exception {
        String payload = objectMapper.writeValueAsString(
                new CreateUrlRequestFixture("https://www.anthropic.com", null, null));

        String response = mockMvc.perform(post("/api/urls")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.shortUrl", startsWith("http://localhost:8080/")))
                .andReturn().getResponse().getContentAsString();

        String code = objectMapper.readTree(response).get("code").asText();

        mockMvc.perform(get("/" + code))
                .andExpect(status().is3xxRedirection());

        mockMvc.perform(get("/api/urls/" + code))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.longUrl").value("https://www.anthropic.com"));

        mockMvc.perform(get("/api/urls/" + code + "/analytics"))
                .andExpect(status().isOk());

        mockMvc.perform(delete("/api/urls/" + code))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/" + code))
                .andExpect(status().isNotFound());
    }

    @Test
    void createShortUrl_rejectsInvalidUrl() throws Exception {
        String payload = objectMapper.writeValueAsString(
                new CreateUrlRequestFixture("not-a-url", null, null));

        mockMvc.perform(post("/api/urls")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isBadRequest());
    }

    @Test
    void getMetadata_forUnknownCode_returnsNotFound() throws Exception {
        mockMvc.perform(get("/api/urls/doesnotexist"))
                .andExpect(status().isNotFound());
    }

    private record CreateUrlRequestFixture(String longUrl, String customAlias, Long expiresInSeconds) {
    }
}
