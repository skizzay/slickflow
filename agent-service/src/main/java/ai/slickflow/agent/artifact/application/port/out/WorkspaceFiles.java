package ai.slickflow.agent.artifact.application.port.out;

import ai.slickflow.agent.artifact.domain.ArtifactState.Pin;
import ai.slickflow.agent.artifact.domain.ArtifactState.Snapshot;

public interface WorkspaceFiles {
    void restore(Pin pin, Snapshot snapshot);
    void verify(Pin pin, Snapshot snapshot);
}
