package com.schwab.orchestrator.core;

import org.springframework.data.jpa.repository.JpaRepository;

public interface RunRepository extends JpaRepository<RunEntity, String> {
}
