package com.schwab.orchestrator.workspace;

/**
 * One complete file an agent proposes, as parsed out of its output.
 *
 * @param path    path relative to the repository root, exactly as the agent wrote it
 * @param content the full file contents
 */
public record ProposedFile(String path, String content) {

    public int lineCount() {
        return content.isEmpty() ? 0 : content.split("\\R", -1).length;
    }
}
