package com.schwab.urlshortener.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/**
 * Request body for creating a short link. {@code alias} is optional: when absent, a random code
 * is generated; when present, it must match the fixed alias pattern and is used verbatim as the
 * resulting code. Validation of a non-null alias against the pattern happens at the controller
 * boundary via Jakarta Validation; a {@code null} alias is valid and simply skips the pattern
 * check.
 */
public record CreateShortLinkRequest(
    @NotBlank(message = "longUrl must not be blank")
    @Pattern(regexp = "^https?://\\S+$", message = "longUrl must be a valid http(s) URL")
    String longUrl,

    @Pattern(
        regexp = "^[A-Za-z0-9_-]{3,32}$",
        message = "alias must be 3-32 characters of letters, digits, underscore or hyphen"
    )
    String alias
) {
}
