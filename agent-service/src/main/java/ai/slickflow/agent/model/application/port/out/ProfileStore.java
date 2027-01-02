package ai.slickflow.agent.model.application.port.out;

import ai.slickflow.agent.model.domain.ModelProfile;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** installAll commits the complete validated batch or nothing; exact reimports are idempotent. */
public interface ProfileStore {
    void installAll(List<ModelProfile> profiles);
    Optional<ModelProfile> find(UUID id);
}
