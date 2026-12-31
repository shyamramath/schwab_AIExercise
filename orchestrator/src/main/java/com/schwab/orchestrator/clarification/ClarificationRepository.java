package com.schwab.orchestrator.clarification;

import com.schwab.orchestrator.core.StageType;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ClarificationRepository extends JpaRepository<ClarificationEntity, Long> {

    List<ClarificationEntity> findByRunIdOrderByRaisedAtAsc(String runId);

    List<ClarificationEntity> findByRunIdAndStageTypeAndStageRevision(String runId, StageType stageType,
                                                                      int stageRevision);
}
