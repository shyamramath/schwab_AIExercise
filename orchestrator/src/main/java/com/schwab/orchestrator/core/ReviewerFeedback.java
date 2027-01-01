package com.schwab.orchestrator.core;

/**
 * Why a human rejected a stage's earlier output.
 *
 * <p>Without this reaching the agent, rejecting a stage only discards the work and re-runs it with
 * identical inputs - the reviewer's reasoning stays in the approval record and the agent regenerates
 * blind. Carrying it on {@link RunView} is what makes a rejection a correction rather than another
 * roll of the dice.
 *
 * @param stage    the stage that was rejected
 * @param revision the revision the rejection applied to
 * @param approver who rejected it
 * @param comment  what they said was wrong
 */
public record ReviewerFeedback(StageType stage, int revision, String approver, String comment) {
}
