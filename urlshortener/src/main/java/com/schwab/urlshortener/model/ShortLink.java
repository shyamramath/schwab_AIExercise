package com.schwab.urlshortener.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.Objects;

/**
 * A persisted mapping from a unique short code to the long URL it resolves to.
 * Immutable after creation: a short link's code and target never change once minted.
 */
@Entity
@Table(
    name = "short_link",
    indexes = @Index(name = "idx_short_link_code", columnList = "code", unique = true)
)
public class ShortLink {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "code", nullable = false, unique = true, length = 32)
    private String code;

    @Lob
    @Column(name = "long_url", nullable = false)
    private String longUrl;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected ShortLink() {
        // required by JPA; not for application use
    }

    public ShortLink(String code, String longUrl, Instant createdAt) {
        this.code = Objects.requireNonNull(code, "code must not be null");
        this.longUrl = Objects.requireNonNull(longUrl, "longUrl must not be null");
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt must not be null");
    }

    public Long getId() {
        return id;
    }

    public String getCode() {
        return code;
    }

    public String getLongUrl() {
        return longUrl;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
