package com.schwab.orchestrator.gate;

public record GateResult(boolean passed, String reason) {

    public static GateResult pass() {
        return new GateResult(true, "ok");
    }

    public static GateResult pass(String reason) {
        return new GateResult(true, reason);
    }

    public static GateResult fail(String reason) {
        return new GateResult(false, reason);
    }
}
