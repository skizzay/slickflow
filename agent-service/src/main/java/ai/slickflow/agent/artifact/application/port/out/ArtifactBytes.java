package ai.slickflow.agent.artifact.application.port.out;

import ai.slickflow.agent.artifact.domain.ArtifactState.Key;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ArtifactBytes {
    Optional<byte[]> read(Key key);
    void promote(Key key, byte[] bytes);
    boolean reap(Key key);
    List<Key> candidates(UUID project, UUID after, int limit);
}
