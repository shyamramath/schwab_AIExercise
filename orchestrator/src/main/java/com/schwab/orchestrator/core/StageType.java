package com.schwab.orchestrator.core;

/**
 * The SDLC lifecycle stages the orchestrator coordinates, each belonging to one AI-DLC
 * {@link Phase}. REQUIREMENTS and ARCHITECTURE run sequentially; TEST and DOCUMENTATION both
 * depend only on IMPLEMENTATION and run in parallel, synchronizing before RELEASE_READINESS.
 */
public enum StageType {

    REQUIREMENTS(Phase.INCEPTION),
    ARCHITECTURE(Phase.INCEPTION),
    IMPLEMENTATION(Phase.CONSTRUCTION),
    TEST(Phase.CONSTRUCTION),
    DOCUMENTATION(Phase.CONSTRUCTION),
    RELEASE_READINESS(Phase.VALIDATION);

    private final Phase phase;

    StageType(Phase phase) {
        this.phase = phase;
    }

    public Phase phase() {
        return phase;
    }
}
