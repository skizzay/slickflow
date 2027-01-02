package ai.slickflow.agent.session.application.port.out;

import java.util.UUID;

public interface WorkspaceReadiness {
    void verify(UUID runId);
}
