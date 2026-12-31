package com.schwab.orchestrator.core;

import com.schwab.orchestrator.gate.EntryGate;
import com.schwab.orchestrator.gate.ExitGate;

import java.util.Set;

/**
 * Definition (not per-run state) of one node in the SDLC dependency graph: what it depends
 * on, its entry/exit gates, whether it needs human approval, and its retry budget.
 */
public record StageNode(StageType type, Set<StageType> dependsOn, EntryGate entryGate, ExitGate exitGate,
                         boolean requiresApproval, int maxRetries) {
}
