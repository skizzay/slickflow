package ai.slickflow.agent.artifact.application.port.in;

import java.util.UUID;

public interface VerifyWorkspace {
    void verifyIfPinned(UUID runId);
}
