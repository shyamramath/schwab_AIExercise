package com.schwab.orchestrator.gate;

/** Evaluated before a stage's agent is dispatched. */
@FunctionalInterface
public interface EntryGate {

    GateResult evaluate(GateContext context);

    static EntryGate alwaysPass() {
        return ctx -> GateResult.pass();
    }
}
