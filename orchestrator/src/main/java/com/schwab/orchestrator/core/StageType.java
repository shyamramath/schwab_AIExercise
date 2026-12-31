package com.schwab.orchestrator.core;

/**
 * The SDLC lifecycle stages the orchestrator coordinates. REQUIREMENTS and
 * ARCHITECTURE run sequentially; TEST and DOCUMENTATION both depend only on
 * IMPLEMENTATION and run in parallel, synchronizing before RELEASE_READINESS.
 */
public enum StageType {
    REQUIREMENTS,
    ARCHITECTURE,
    IMPLEMENTATION,
    TEST,
    DOCUMENTATION,
    RELEASE_READINESS
}
