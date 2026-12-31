package com.schwab.orchestrator.api;

import com.schwab.orchestrator.audit.AuditEventEntity;
import com.schwab.orchestrator.audit.AuditEventType;
import com.schwab.orchestrator.core.StageType;

import java.time.Instant;

public record AuditEventResponse(Long id, Instant timestamp, StageType stage, AuditEventType eventType,
                                  String message, String payload, Long causedByEventId) {

    public static AuditEventResponse from(AuditEventEntity event) {
        return new AuditEventResponse(event.getId(), event.getTimestamp(), event.getStageType(),
                event.getEventType(), event.getMessage(), event.getPayload(), event.getCausedByEventId());
    }
}
