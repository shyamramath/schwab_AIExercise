package com.schwab.orchestrator.agent;

import com.schwab.orchestrator.core.StageType;

public interface Agent {

    StageType stage();

    AgentOutput execute(AgentContext context);
}
