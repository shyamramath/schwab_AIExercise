package com.schwab.orchestrator.core;

import com.schwab.orchestrator.agent.AgentOutput;
import com.schwab.orchestrator.clarification.ClarificationQuestion;
import com.schwab.orchestrator.gate.PolicyViolation;
import com.schwab.orchestrator.verify.VerificationResult;

import java.util.List;

/**
 * Result of running one stage's agent (including its in-stage retries) off the scheduling
 * thread. It is a pure value: the engine's main thread is what persists and audits it, so
 * nothing touching JPA runs on the parallel stage threads.
 *
 * @param attempts      how many times the agent was invoked before settling
 * @param retryReasons  gate/agent failure reason for each attempt that was retried
 */
public record StageAttemptOutcome(StageType stageType, Kind kind, AgentOutput output,
                                   List<PolicyViolation> violations, String reason, int attempts,
                                   List<String> retryReasons, List<ClarificationQuestion> questions,
                                   VerificationResult verification) {

    public enum Kind {
        /** Entry gate refused to dispatch the agent at all. */
        ENTRY_GATE_FAILED,
        /** Output satisfied the exit gate and needs no human sign-off. */
        PASSED,
        /** Output is valid but is held for human sign-off (approval stage, or forced by policy). */
        NEEDS_APPROVAL,
        /** The agent raised questions it needs a human to answer before this stage can be trusted. */
        NEEDS_CLARIFICATION,
        /** Output never satisfied the exit gate, or the agent errored, and retries are exhausted. */
        FAILED
    }

    public static StageAttemptOutcome entryGateFailed(StageType stageType, String reason) {
        return new StageAttemptOutcome(stageType, Kind.ENTRY_GATE_FAILED, null, List.of(), reason, 0,
                List.of(), List.of(), null);
    }

    public boolean hasOutput() {
        return output != null;
    }
}
