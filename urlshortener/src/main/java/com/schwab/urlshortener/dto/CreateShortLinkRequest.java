package com.schwab.urlshortener.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record CreateShortLinkRequest(
    @NotBlank(message = "longUrl must not be blank")
    @Pattern(regexp = "^https?://\\S+$", message = "longUrl must be a valid http(s) URL")
    String longUrl
) {
}
