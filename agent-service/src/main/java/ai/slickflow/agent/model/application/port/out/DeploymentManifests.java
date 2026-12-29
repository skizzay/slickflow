package ai.slickflow.agent.model.application.port.out;

import ai.slickflow.agent.model.domain.DeploymentManifest;
import java.util.Optional;
import java.util.UUID;

public interface DeploymentManifests {
    Optional<DeploymentManifest> find(UUID profileId);
}
