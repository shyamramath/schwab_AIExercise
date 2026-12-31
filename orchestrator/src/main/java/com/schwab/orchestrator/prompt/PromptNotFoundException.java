package com.schwab.orchestrator.prompt;

public class PromptNotFoundException extends RuntimeException {

    public PromptNotFoundException(String relativePath, String overrideDir) {
        super("No prompt found at '" + relativePath + "' on the classpath"
                + (overrideDir == null || overrideDir.isBlank()
                ? "" : " or under the configured prompt directory '" + overrideDir + "'"));
    }
}
