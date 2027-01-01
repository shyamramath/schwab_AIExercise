package com.schwab.urlshortener.service;

import com.schwab.urlshortener.config.ShortenerProperties;
import com.schwab.urlshortener.exception.CodeGenerationException;
import com.schwab.urlshortener.repository.ShortLinkRepository;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;

/**
 * Generates random base62 short codes and verifies uniqueness against the repository.
 * The existence check is an optimization to avoid failed inserts under the common case;
 * the database's unique constraint on {@code code} remains the actual safety net against
 * a collision race.
 */
@Service
public class CodeGeneratorService {

    private static final String ALPHABET =
        "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";

    private final ShortLinkRepository repository;
    private final ShortenerProperties properties;
    private final SecureRandom random = new SecureRandom();

    public CodeGeneratorService(ShortLinkRepository repository, ShortenerProperties properties) {
        this.repository = repository;
        this.properties = properties;
    }

    /**
     * Produces a code not currently in use, trying up to
     * {@code app.shortener.code-generation-max-attempts} random candidates.
     *
     * @throws CodeGenerationException if every attempt collides with an existing code
     */
    public String generateUniqueCode() {
        int maxAttempts = properties.codeGenerationMaxAttempts();
        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            String candidate = randomCode(properties.codeLength());
            if (!repository.existsByCode(candidate)) {
                return candidate;
            }
        }
        throw new CodeGenerationException(
            "Unable to generate a unique code after " + maxAttempts + " attempts");
    }

    private String randomCode(int length) {
        StringBuilder builder = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            builder.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return builder.toString();
    }
}
