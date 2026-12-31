package com.schwab.orchestrator.api;

import com.schwab.orchestrator.clarification.ClarificationEntity;
import com.schwab.orchestrator.core.StageType;

import java.time.Instant;

/**
 * A question an agent is waiting on, or the answer it was given. {@code whyItMatters} is what makes
 * this answerable by a human who is not the agent: it says what changes either way.
 */
public record ClarificationResponse(Long id, StageType askedBy, int stageRevision, String question,
                                     String whyItMatters, String answer, String answeredBy,
                                     Instant raisedAt, Instant answeredAt, boolean answered) {

    public static ClarificationResponse from(ClarificationEntity clarification) {
        return new ClarificationResponse(clarification.getId(), clarification.getStageType(),
                clarification.getStageRevision(), clarification.getQuestion(),
                clarification.getWhyItMatters(), clarification.getAnswer(), clarification.getAnsweredBy(),
                clarification.getRaisedAt(), clarification.getAnsweredAt(), clarification.isAnswered());
    }
}
