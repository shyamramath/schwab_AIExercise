package com.schwab.urlshortener.exception;

/**
 * Raised when a unique short code could not be generated within the configured
 * number of attempts.
 */
public class CodeGenerationException extends RuntimeException {

    public CodeGenerationException(String message) {
        super(message);
    }
}
