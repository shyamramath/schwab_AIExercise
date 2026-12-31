package com.schwab.orchestrator.core;

import java.util.Arrays;
import java.util.List;

/**
 * The AI-DLC phases a run passes through. Phases group stages into the units a human actually
 * reasons about: what are we building, build it, is it fit to ship.
 *
 * <p>They are not a second scheduler - the DAG still decides what runs when. What a phase adds is a
 * boundary: the point at which the run's state is snapshotted and committed, so progress is
 * reviewable and resumable at a granularity bigger than a single stage.
 */
public enum Phase {

    /** Establish what is being built: normalise the request, resolve ambiguity, agree a design. */
    INCEPTION("Inception", "Intent is clarified and a design is agreed"),

    /** Build it: the code change, its tests, and its documentation. */
    CONSTRUCTION("Construction", "The change is implemented, tested, and documented"),

    /** Decide whether it ships: verify the evidence and return a GO or NO-GO. */
    VALIDATION("Validation", "The accumulated evidence is judged fit to release");

    private final String displayName;
    private final String intent;

    Phase(String displayName, String intent) {
        this.displayName = displayName;
        this.intent = intent;
    }

    public String displayName() {
        return displayName;
    }

    public String intent() {
        return intent;
    }

    /** The stages belonging to this phase, in pipeline order. */
    public List<StageType> stages() {
        return Arrays.stream(StageType.values())
                .filter(stage -> stage.phase() == this)
                .toList();
    }

    public boolean isAfter(Phase other) {
        return ordinal() > other.ordinal();
    }
}
