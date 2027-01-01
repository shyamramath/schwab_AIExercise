package com.schwab.urlshortener.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.schwab.urlshortener.dto.CreateShortLinkRequest;
import com.schwab.urlshortener.model.IdempotencyKey;
import com.schwab.urlshortener.repository.IdempotencyKeyRepository;
import org.springframework.stereotype.Service;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;

/**
 * Owns the read/renew-or-insert lifecycle of idempotency key records, keeping that concern out
 * of {@link ShortLinkService}. Callers write a record only after a successful creation; a failed
 * attempt must never reach {@link #recordSuccess}.
 */
@Service
public class IdempotencyService {

    private final IdempotencyKeyRepository repository;
    private final ObjectMapper objectMapper;

    public IdempotencyService(IdempotencyKeyRepository repository, ObjectMapper objectMapper) {
        this.repository = repository;
        this.objectMapper = objectMapper;
    }

    /**
     * Computes a SHA-256 fingerprint of the canonical JSON representation of the request, so
     * that semantically identical bodies hash identically.
     *
     * @throws IllegalStateException if the request cannot be serialized or SHA-256 is unavailable
     */
    public String computeFingerprint(CreateShortLinkRequest request) {
        byte[] canonical = serialize(request);
        byte[] hash = sha256(canonical);
        return HexFormat.of().formatHex(hash);
    }

    public Optional<IdempotencyKey> findRecord(String keyValue) {
        return repository.findByKeyValue(keyValue);
    }

    /**
     * A record is expired once its age exceeds {@code ttl} at the moment of lookup; an expired
     * record is treated as if it did not exist, so the request is processed as a fresh attempt.
     */
    public boolean isExpired(IdempotencyKey record, Duration ttl) {
        return record.getCreatedAt().plus(ttl).isBefore(Instant.now());
    }

    /**
     * Persists the outcome of a successful creation under the given key. Renews an existing
     * (necessarily expired, since a live match is replayed before this is reached) row in place
     * rather than deleting and re-inserting, to avoid a transient unique-constraint clash at
     * flush time within the same transaction.
     */
    public void recordSuccess(String keyValue, String fingerprint, Long shortLinkId) {
        Optional<IdempotencyKey> existing = repository.findByKeyValue(keyValue);
        if (existing.isPresent()) {
            existing.get().renew(fingerprint, shortLinkId, Instant.now());
        } else {
            repository.save(new IdempotencyKey(keyValue, fingerprint, shortLinkId, Instant.now()));
        }
    }

    private byte[] serialize(CreateShortLinkRequest request) {
        try {
            return objectMapper.writeValueAsBytes(request);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Unable to serialize request for idempotency fingerprint", e);
        }
    }

    private byte[] sha256(byte[] input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return digest.digest(input);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not available", e);
        }
    }
}
