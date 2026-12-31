package com.schwab.urlshortener.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "click_events", indexes = {
        @Index(name = "idx_click_events_code", columnList = "shortUrlCode")
})
public class ClickEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 32)
    private String shortUrlCode;

    @Column(nullable = false)
    private Instant clickedAt;

    @Column(length = 512)
    private String referrer;

    @Column(length = 512)
    private String userAgent;

    protected ClickEvent() {
        // JPA
    }

    public ClickEvent(String shortUrlCode, Instant clickedAt, String referrer, String userAgent) {
        this.shortUrlCode = shortUrlCode;
        this.clickedAt = clickedAt;
        this.referrer = referrer;
        this.userAgent = userAgent;
    }

    public Long getId() {
        return id;
    }

    public String getShortUrlCode() {
        return shortUrlCode;
    }

    public Instant getClickedAt() {
        return clickedAt;
    }

    public String getReferrer() {
        return referrer;
    }

    public String getUserAgent() {
        return userAgent;
    }
}
