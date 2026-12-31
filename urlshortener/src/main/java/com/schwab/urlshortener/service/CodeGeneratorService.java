package com.schwab.urlshortener.service;

import org.springframework.stereotype.Service;

import java.security.SecureRandom;

/**
 * Generates random base62 codes for short URLs. Collision handling (retry on a
 * different random code) is the caller's responsibility (see UrlService), since
 * only the repository knows which codes are already taken.
 */
@Service
public class CodeGeneratorService {

    private static final String ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
    private final SecureRandom random = new SecureRandom();

    public String generate(int length) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return sb.toString();
    }
}
