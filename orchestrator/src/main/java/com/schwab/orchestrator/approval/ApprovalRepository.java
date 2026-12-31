package com.schwab.orchestrator.approval;

import com.schwab.orchestrator.core.StageType;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ApprovalRepository extends JpaRepository<ApprovalEntity, Long> {

    List<ApprovalEntity> findByRunIdOrderByRequestedAtAsc(String runId);

    Optional<ApprovalEntity> findByRunIdAndStageTypeAndStageRevision(String runId, StageType stageType,
                                                                     int stageRevision);

    List<ApprovalEntity> findByDecision(ApprovalDecision decision);
}
