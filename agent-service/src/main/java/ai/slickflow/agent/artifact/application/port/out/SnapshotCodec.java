package ai.slickflow.agent.artifact.application.port.out;

import ai.slickflow.agent.artifact.domain.ArtifactState.Snapshot;

public interface SnapshotCodec {
    byte[] encode(Snapshot snapshot);
    Snapshot decode(byte[] bytes);
}
