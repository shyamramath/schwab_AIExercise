package com.schwab.urlshortener.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.Objects;

/**
 * Records that a given {@code Idempotency-Key} has already produced a successful link creation.
 * Stores only a reference to the resulting {@link ShortLink} row, not a copy of the response —
 * replays are re-rendered from that row through the same mapper the creation path uses, so the
 * two can never diverge. Only successful creations are recorded here; a failed attempt never
 * reaches this table, so a retry after a failure is always re-validated from scratch.
 */
@Entity
@Table(
    name = "idempotency_key",
    indexes = @Index(name = "idx_idempotency_key_value", columnList = "key_value", unique = true)
)
public class IdempotencyKey {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "key_value", nullable = false, unique = true, length = 255)
    private String keyValue;

    @Column(name = "fingerprint", nullable = false, length = 64)
    private String fingerprint;

    @Column(name = "short_link_id", nullable = false)
    private Long shortLinkId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected IdempotencyKey() {
        // required by JPA; not for application use
    }

    public IdempotencyKey(String keyValue, String fingerprint, Long shortLinkId, Instant createdAt) {
        this.keyValue = Objects.requireNonNull(keyValue, "keyValue must not be null");
        this.fingerprint = Objects.requireNonNull(fingerprint, "fingerprint must not be null");
        this.shortLinkId = Objects.requireNonNull(shortLinkId, "shortLinkId must not be null");
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt must not be null");
    }

    public Long getId() {
        return id;
    }

    public String getKeyValue() {
        return keyValue;
    }

    public String getFingerprint() {
        return fingerprint;
    }

    public Long getShortLinkId() {
        return shortLinkId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    /**
     * Renews this record in place for a new successful creation under the same key, reusing the
     * row rather than deleting and re-inserting — a delete-then-insert within the same flush
     * would risk a transient unique-constraint clash on {@code key_value}.
     */
    public void renew(String fingerprint, Long shortLinkId, Instant createdAt) {
        this.fingerprint = Objects.requireNonNull(fingerprint, "fingerprint must not be null");
        this.shortLinkId = Objects.requireNonNull(shortLinkId, "shortLinkId must not be null");
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt must not be null");
    }
}
