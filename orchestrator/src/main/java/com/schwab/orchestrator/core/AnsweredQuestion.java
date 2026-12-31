package com.schwab.orchestrator.core;

/**
 * A clarification a human has answered, as agents see it. Carried on {@link RunView} so every
 * stage downstream of the question works from the answer rather than re-deriving an assumption.
 */
public record AnsweredQuestion(StageType askedBy, String question, String answer, String answeredBy) {
}
