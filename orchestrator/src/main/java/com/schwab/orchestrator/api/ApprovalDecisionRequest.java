package com.schwab.orchestrator.api;

import com.schwab.orchestrator.core.StageType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record ApprovalDecisionRequest(@NotNull StageType stage, @NotNull Boolean approved,
                                       @NotBlank @Size(max = 128) String approver,
                                       @Size(max = 2000) String comment) {
}
