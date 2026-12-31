package com.schwab.orchestrator.api;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * Answers to one or more questions an agent raised. Several can be submitted together because a
 * stage holds until every one of its questions is answered - answering them one call at a time
 * would just re-tick the run for no reason.
 */
public record AnswerRequest(@NotBlank @Size(max = 128) String answeredBy,
                             @NotEmpty @Valid List<Answer> answers) {

    public record Answer(@NotNull Long questionId, @NotBlank @Size(max = 4000) String answer) {
    }
}
