package com.schwab.urlshortener.exception;

/**
 * Raised when a requested short code has no corresponding stored link.
 */
public class ShortLinkNotFoundException extends RuntimeException {

    public ShortLinkNotFoundException(String code) {
        super("No short link found for code: " + code);
    }
}
