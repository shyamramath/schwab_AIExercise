package com.schwab.orchestrator.audit;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface AuditEventRepository extends JpaRepository<AuditEventEntity, Long> {

    List<AuditEventEntity> findByRunIdOrderByTimestampAsc(String runId);

    List<AuditEventEntity> findByEventType(AuditEventType eventType);
}
