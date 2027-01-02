package ai.slickflow.agent.session.application.port.out;

import ai.slickflow.agent.session.domain.ApiState.PublicProfile;
import java.util.Optional;
import java.util.UUID;

public interface ModelPins {
    PublicProfile resolve(UUID id);
    Optional<PublicProfile> visible(UUID id);
}
