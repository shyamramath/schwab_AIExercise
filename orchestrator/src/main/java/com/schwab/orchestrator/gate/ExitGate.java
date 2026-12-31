package com.schwab.orchestrator.gate;

/** Evaluated after a stage's agent produces output, before the stage is marked PASSED. */
@FunctionalInterface
public interface ExitGate {

    GateResult evaluate(GateContext context);

    static ExitGate alwaysPass() {
        return ctx -> GateResult.pass();
    }
}
