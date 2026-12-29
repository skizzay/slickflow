package ai.slickflow.agent.model.application.port.out;

import ai.slickflow.agent.model.domain.ModelProfile;
import java.util.List;

public interface RegistrySource {
    List<ModelProfile> profiles();
}
