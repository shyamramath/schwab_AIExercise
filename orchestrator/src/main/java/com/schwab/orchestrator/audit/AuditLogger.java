package com.schwab.orchestrator.audit;

import com.schwab.orchestrator.core.StageType;
import org.springframework.stereotype.Component;

import java.time.Instant;

@Component
public class AuditLogger {

    private final AuditEventRepository repository;

    public AuditLogger(AuditEventRepository repository) {
        this.repository = repository;
    }

    public AuditEventEntity log(String runId, StageType stageType, AuditEventType eventType, String message) {
        return log(runId, stageType, eventType, message, null, null);
    }

    public AuditEventEntity log(String runId, StageType stageType, AuditEventType eventType, String message,
                                 String payload, Long causedByEventId) {
        AuditEventEntity event = new AuditEventEntity(runId, stageType, eventType, message, payload,
                causedByEventId, Instant.now());
        return repository.save(event);
    }
}
