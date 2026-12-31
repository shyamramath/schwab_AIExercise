package com.schwab.orchestrator.core;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "runs")
public class RunEntity {

    @Id
    private String id;

    @Column(nullable = false, length = 64)
    private String scenarioTag;

    @Lob
    @Column(nullable = false)
    private String featureRequest;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private RunStatus status;

    @Column(nullable = false)
    private Instant createdAt;

    private Instant updatedAt;

    private Instant completedAt;

    protected RunEntity() {
        // JPA
    }

    public RunEntity(String id, String scenarioTag, String featureRequest, RunStatus status, Instant createdAt) {
        this.id = id;
        this.scenarioTag = scenarioTag;
        this.featureRequest = featureRequest;
        this.status = status;
        this.createdAt = createdAt;
        this.updatedAt = createdAt;
    }

    public String getId() {
        return id;
    }

    public String getScenarioTag() {
        return scenarioTag;
    }

    public String getFeatureRequest() {
        return featureRequest;
    }

    public RunStatus getStatus() {
        return status;
    }

    public void setStatus(RunStatus status) {
        this.status = status;
        this.updatedAt = Instant.now();
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public Instant getCompletedAt() {
        return completedAt;
    }

    public void setCompletedAt(Instant completedAt) {
        this.completedAt = completedAt;
    }
}
