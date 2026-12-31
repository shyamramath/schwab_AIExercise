package com.schwab.orchestrator.retry;

import com.schwab.orchestrator.audit.AuditEventType;
import com.schwab.orchestrator.audit.AuditLogger;
import com.schwab.orchestrator.core.DagDefinition;
import com.schwab.orchestrator.core.StageExecutionEntity;
import com.schwab.orchestrator.core.StageExecutionRepository;
import com.schwab.orchestrator.core.StageNode;
import com.schwab.orchestrator.core.StageStatus;
import com.schwab.orchestrator.core.StageType;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Reverts a run to its last good checkpoint when a stage fails permanently (retries
 * exhausted) or a human rejects an approval. The failing/rejected stage and everything
 * downstream of it (transitively, via the DAG) is marked ROLLED_BACK and reset to PENDING
 * so the engine re-plans and re-executes it - this is what makes execution non-linear
 * rather than a simple forward chain.
 */
@Component
public class RollbackManager {

    private final StageExecutionRepository stageExecutionRepository;
    private final AuditLogger auditLogger;
    private final Map<StageType, StageNode> nodesByType;

    public RollbackManager(StageExecutionRepository stageExecutionRepository, AuditLogger auditLogger) {
        this.stageExecutionRepository = stageExecutionRepository;
        this.auditLogger = auditLogger;
        this.nodesByType = DagDefinition.defaultPipeline().stream()
                .collect(Collectors.toMap(StageNode::type, n -> n));
    }

    /** Rolls back {@code fromStage} and every stage downstream of it, resetting them to re-run. */
    public void rollbackFrom(String runId, StageType fromStage, String reason) {
        List<StageExecutionEntity> executions = stageExecutionRepository.findByRunId(runId);
        Set<StageType> toRollback = downstreamClosureIncluding(fromStage);

        for (StageExecutionEntity execution : executions) {
            if (toRollback.contains(execution.getStageType())) {
                execution.setStatus(StageStatus.ROLLED_BACK);
                stageExecutionRepository.save(execution);
                auditLogger.log(runId, execution.getStageType(), AuditEventType.STAGE_ROLLED_BACK,
                        "Rolled back: " + reason);

                execution.incrementRevision();
                execution.setStatus(StageStatus.PENDING);
                execution.setOutputContent(null);
                execution.setOutputHash(null);
                stageExecutionRepository.save(execution);
                auditLogger.log(runId, execution.getStageType(), AuditEventType.STAGE_REPLANNED,
                        "Re-queued for revision " + execution.getRevision() + " after rollback");
            }
        }
    }

    private Set<StageType> downstreamClosureIncluding(StageType root) {
        Set<StageType> closure = new java.util.HashSet<>();
        closure.add(root);
        boolean changed = true;
        while (changed) {
            changed = false;
            for (StageNode node : nodesByType.values()) {
                if (!closure.contains(node.type()) && node.dependsOn().stream().anyMatch(closure::contains)) {
                    closure.add(node.type());
                    changed = true;
                }
            }
        }
        return closure;
    }
}
