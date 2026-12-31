package com.schwab.orchestrator.core;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * Per-run, per-stage execution state. One row per (runId, stageType), re-used across
 * retries and re-plans (attemptCount/revision track how many times it has executed).
 */
@Entity
@Table(name = "stage_executions", indexes = {
        @Index(name = "idx_stage_exec_run", columnList = "runId")
})
public class StageExecutionEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 64)
    private String runId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private StageType stageType;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private StageStatus status;

    @Lob
    private String outputContent;

    @Column(length = 128)
    private String outputHash;

    /** Hash of the concatenated upstream outputs this execution was computed from - used for stale detection. */
    @Column(length = 128)
    private String inputHashSnapshot;

    private int attemptCount;

    /** Incremented every time this stage is re-planned/rolled back and re-run, for lineage. */
    private int revision;

    /** How many times this stage has stopped to ask a human a question, bounded by configuration. */
    private int clarificationRounds;

    private Instant startedAt;

    private Instant completedAt;

    protected StageExecutionEntity() {
        // JPA
    }

    public StageExecutionEntity(String runId, StageType stageType, StageStatus status) {
        this.runId = runId;
        this.stageType = stageType;
        this.status = status;
        this.attemptCount = 0;
        this.revision = 0;
    }

    public Long getId() {
        return id;
    }

    public String getRunId() {
        return runId;
    }

    public StageType getStageType() {
        return stageType;
    }

    public StageStatus getStatus() {
        return status;
    }

    public void setStatus(StageStatus status) {
        this.status = status;
    }

    public String getOutputContent() {
        return outputContent;
    }

    public void setOutputContent(String outputContent) {
        this.outputContent = outputContent;
    }

    public String getOutputHash() {
        return outputHash;
    }

    public void setOutputHash(String outputHash) {
        this.outputHash = outputHash;
    }

    public String getInputHashSnapshot() {
        return inputHashSnapshot;
    }

    public void setInputHashSnapshot(String inputHashSnapshot) {
        this.inputHashSnapshot = inputHashSnapshot;
    }

    public int getAttemptCount() {
        return attemptCount;
    }

    public void incrementAttemptCount() {
        this.attemptCount++;
    }

    public int getRevision() {
        return revision;
    }

    public int getClarificationRounds() {
        return clarificationRounds;
    }

    public void incrementClarificationRounds() {
        this.clarificationRounds++;
    }

    public void incrementRevision() {
        this.revision++;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    public void setStartedAt(Instant startedAt) {
        this.startedAt = startedAt;
    }

    public Instant getCompletedAt() {
        return completedAt;
    }

    public void setCompletedAt(Instant completedAt) {
        this.completedAt = completedAt;
    }

    public StageOutputView toView() {
        return new StageOutputView(stageType, status, outputContent, outputHash);
    }
}
