package com.schwab.urlshortener.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record CreateUrlRequest(

        @NotBlank(message = "longUrl must not be blank")
        @Pattern(regexp = "^https?://.+", message = "longUrl must start with http:// or https://")
        @Size(max = 2048, message = "longUrl must be at most 2048 characters")
        String longUrl,

        @Pattern(regexp = "^[A-Za-z0-9_-]{3,32}$", message = "customAlias must be 3-32 alphanumeric/underscore/hyphen characters")
        String customAlias,

        Long expiresInSeconds
) {
}
