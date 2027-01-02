package ai.slickflow.agent.model.application.port.out;

import ai.slickflow.agent.model.domain.InferenceState.Completion;
import ai.slickflow.agent.model.domain.InferenceState.QualificationReport;
import ai.slickflow.agent.model.domain.InferenceState.Request;
import ai.slickflow.agent.model.domain.ModelProfile;

/** Blocking bounded I/O; never invoke on an event-loop or inside a database transaction. */
public interface InferenceGateway {
    Completion complete(ModelProfile profile, Request request);
    QualificationReport qualify(ModelProfile profile);
}
