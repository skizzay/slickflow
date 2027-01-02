package ai.slickflow.agent.artifact.application.port.in;

import ai.slickflow.agent.artifact.domain.ArtifactState.Key;
import ai.slickflow.agent.artifact.domain.ArtifactState.Metadata;
import ai.slickflow.agent.artifact.domain.ArtifactState.Pin;
import ai.slickflow.agent.artifact.domain.ArtifactState.Snapshot;
import ai.slickflow.agent.artifact.domain.ArtifactState.Sweep;
import java.util.UUID;

public interface ManageArtifacts {
    Metadata promote(UUID authorizedProject, Key key, String digest, byte[] bytes);
    byte[] read(UUID authorizedProject, Key key);
    Metadata capture(UUID authorizedProject, Key key, Snapshot snapshot);
    void pin(UUID authorizedProject, Pin pin);
    Snapshot restore(UUID authorizedProject, UUID runId);
    /** Trusted maintenance operation over an explicit opaque orphan candidate. */
    boolean reap(Key key);
    Sweep sweep(UUID project, UUID after, int limit);
}
