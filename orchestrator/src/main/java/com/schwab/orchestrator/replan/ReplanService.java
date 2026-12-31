package com.schwab.orchestrator.replan;

import com.schwab.orchestrator.core.DagDefinition;
import com.schwab.orchestrator.core.StageExecutionEntity;
import com.schwab.orchestrator.core.StageExecutionRepository;
import com.schwab.orchestrator.core.StageNode;
import com.schwab.orchestrator.core.StageStatus;
import com.schwab.orchestrator.core.StageType;
import com.schwab.orchestrator.retry.RollbackManager;
import org.springframework.stereotype.Component;

import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Detects when a stage that already PASSED was computed from upstream inputs that have
 * since changed (e.g. architecture was revised after rejection and re-approved with
 * different content) and triggers a rollback/re-plan of that stage and everything
 * downstream - the "dynamically re-plan when upstream outputs change" requirement.
 */
@Component
public class ReplanService {

    private final StageExecutionRepository stageExecutionRepository;
    private final RollbackManager rollbackManager;
    private final Map<StageType, StageNode> nodesByType;

    public ReplanService(StageExecutionRepository stageExecutionRepository, RollbackManager rollbackManager) {
        this.stageExecutionRepository = stageExecutionRepository;
        this.rollbackManager = rollbackManager;
        this.nodesByType = DagDefinition.defaultPipeline().stream()
                .collect(Collectors.toMap(StageNode::type, n -> n));
    }

    /** @return true if any stage was replanned (caller should re-tick before scheduling further). */
    public boolean detectAndReplan(String runId) {
        List<StageExecutionEntity> executions = stageExecutionRepository.findByRunId(runId);
        Map<StageType, StageExecutionEntity> byType = executions.stream()
                .collect(Collectors.toMap(StageExecutionEntity::getStageType, e -> e));

        List<StageType> topoOrder = nodesByType.keySet().stream()
                .sorted(Comparator.comparingInt(t -> nodesByType.get(t).dependsOn().size()))
                .toList();

        for (StageType type : topoOrder) {
            StageExecutionEntity execution = byType.get(type);
            StageNode node = nodesByType.get(type);
            if (execution == null || execution.getStatus() != StageStatus.PASSED || node.dependsOn().isEmpty()) {
                continue;
            }
            String currentInputHash = hashUpstreamOutputs(node, byType);
            if (execution.getInputHashSnapshot() != null && !execution.getInputHashSnapshot().equals(currentInputHash)) {
                rollbackManager.rollbackFrom(runId, type,
                        "upstream output changed since this stage last passed (stale input detected)");
                return true;
            }
        }
        return false;
    }

    public String hashUpstreamOutputs(StageNode node, Map<StageType, StageExecutionEntity> byType) {
        String concatenated = node.dependsOn().stream()
                .sorted()
                .map(dep -> {
                    StageExecutionEntity depExec = byType.get(dep);
                    return dep + ":" + (depExec == null ? "" : String.valueOf(depExec.getOutputHash()));
                })
                .collect(Collectors.joining("|"));
        return sha256(concatenated);
    }

    private String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : hash) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
