package com.schwab.orchestrator.audit;

import com.schwab.orchestrator.core.StageType;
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
 * Append-only audit trail entry. {@code causedByEventId} links each event back to the
 * upstream event/decision that produced it, giving audit-grade decision lineage.
 */
@Entity
@Table(name = "audit_events", indexes = {
        @Index(name = "idx_audit_run", columnList = "runId")
})
public class AuditEventEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 64)
    private String runId;

    @Enumerated(EnumType.STRING)
    @Column(length = 32)
    private StageType stageType;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private AuditEventType eventType;

    @Lob
    private String message;

    @Lob
    private String payload;

    private Long causedByEventId;

    @Column(nullable = false)
    private Instant timestamp;

    protected AuditEventEntity() {
        // JPA
    }

    public AuditEventEntity(String runId, StageType stageType, AuditEventType eventType, String message,
                             String payload, Long causedByEventId, Instant timestamp) {
        this.runId = runId;
        this.stageType = stageType;
        this.eventType = eventType;
        this.message = message;
        this.payload = payload;
        this.causedByEventId = causedByEventId;
        this.timestamp = timestamp;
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

    public AuditEventType getEventType() {
        return eventType;
    }

    public String getMessage() {
        return message;
    }

    public String getPayload() {
        return payload;
    }

    public Long getCausedByEventId() {
        return causedByEventId;
    }

    public Instant getTimestamp() {
        return timestamp;
    }
}
