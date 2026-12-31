package com.schwab.orchestrator.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * @param scenarioTag     one of {@code greenfield}, {@code brownfield}, {@code ambiguous} - selects which
 *                        existing source files the Architect Agent is given as real codebase context
 * @param featureRequest  the raw, possibly ambiguous feature request to drive through the pipeline
 */
public record StartRunRequest(
        @NotBlank @Pattern(regexp = "greenfield|brownfield|ambiguous",
                message = "must be one of: greenfield, brownfield, ambiguous") String scenarioTag,
        @NotBlank @Size(max = 8000) String featureRequest) {
}
