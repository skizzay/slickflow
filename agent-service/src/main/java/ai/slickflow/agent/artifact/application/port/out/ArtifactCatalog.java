package ai.slickflow.agent.artifact.application.port.out;

import ai.slickflow.agent.artifact.domain.ArtifactState.Key;
import ai.slickflow.agent.artifact.domain.ArtifactState.Metadata;
import ai.slickflow.agent.artifact.domain.ArtifactState.Pin;
import java.util.Optional;
import java.util.UUID;

public interface ArtifactCatalog {
    void lock(Key key);
    Optional<Metadata> find(Key key);
    void insert(Metadata metadata);
    void pin(Pin pin);
    Optional<Pin> workspace(UUID runId);
}
