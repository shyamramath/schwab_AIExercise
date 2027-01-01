package com.schwab.urlshortener.exception;

/**
 * Thrown when a caller-supplied alias matches a reserved word and cannot be used as a short code.
 */
public class ReservedAliasException extends RuntimeException {

    public ReservedAliasException(String alias) {
        super("Alias '" + alias + "' is reserved and cannot be used");
    }
}
