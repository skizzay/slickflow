package ai.slickflow.agent.model.application.port.in;

import ai.slickflow.agent.model.domain.InferenceState.Completion;
import ai.slickflow.agent.model.domain.InferenceState.QualificationReport;
import ai.slickflow.agent.model.domain.InferenceState.Request;
import ai.slickflow.agent.model.domain.ModelProfile;
import java.util.UUID;

/** Trusted administrator/runtime use cases; caller authorization is a separate inbound policy. */
public interface Models {
    void importProfiles();
    ModelProfile resolve(UUID id);
    Completion complete(UUID id, Request request);
    Completion completePinned(UUID id, String fingerprint, Request request);
    QualificationReport qualify(UUID id);
}
