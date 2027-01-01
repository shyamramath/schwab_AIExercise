package com.schwab.urlshortener.exception;

/**
 * Thrown when an {@code Idempotency-Key} is reused with a request body whose fingerprint does
 * not match the one recorded for the original, unexpired use of that key.
 */
public class IdempotencyKeyConflictException extends RuntimeException {

    public IdempotencyKeyConflictException(String idempotencyKey) {
        super("Idempotency-Key '" + idempotencyKey + "' was already used with a different request body");
    }
}
