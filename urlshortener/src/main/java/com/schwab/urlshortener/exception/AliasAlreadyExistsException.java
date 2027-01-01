package com.schwab.urlshortener.exception;

/**
 * Thrown when a caller-supplied alias is already bound to an existing short link.
 */
public class AliasAlreadyExistsException extends RuntimeException {

    public AliasAlreadyExistsException(String alias) {
        super("Alias '" + alias + "' is already in use");
    }
}
