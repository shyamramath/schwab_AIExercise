package com.schwab.orchestrator.core;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface StageExecutionRepository extends JpaRepository<StageExecutionEntity, Long> {

    List<StageExecutionEntity> findByRunId(String runId);

    Optional<StageExecutionEntity> findByRunIdAndStageType(String runId, StageType stageType);
}
