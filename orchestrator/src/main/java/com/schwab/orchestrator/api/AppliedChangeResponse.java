package com.schwab.orchestrator.api;

import java.util.List;

/** What a successful apply wrote into the repository. */
public record AppliedChangeResponse(String runId, int fileCount, List<String> files) {
}
