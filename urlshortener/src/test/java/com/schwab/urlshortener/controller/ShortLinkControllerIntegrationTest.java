package com.schwab.urlshortener.controller;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Transactional
class ShortLinkControllerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void create_returnsCreatedWithGeneratedCodeAndShortUrl() throws Exception {
        mockMvc.perform(post("/api/v1/links")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"longUrl\":\"https://example.com/some/page\"}"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.code").isNotEmpty())
            .andExpect(jsonPath("$.shortUrl").value(Matchers.startsWith("http://localhost:8080/")))
            .andExpect(jsonPath("$.longUrl").value("https://example.com/some/page"))
            .andExpect(jsonPath("$.createdAt").isNotEmpty());
    }

    @Test
    void create_rejectsBlankLongUrl_withBadRequestProblemDetail() throws Exception {
        mockMvc.perform(post("/api/v1/links")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"longUrl\":\"\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.detail").value(Matchers.containsString("longUrl")));
    }

    @Test
    void create_rejectsUrlWithoutHttpScheme_withBadRequestProblemDetail() throws Exception {
        mockMvc.perform(post("/api/v1/links")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"longUrl\":\"ftp://example.com/file\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.detail").value(Matchers.containsString("longUrl")));
    }
}
