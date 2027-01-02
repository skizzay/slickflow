package ai.slickflow.agent.model.application;

import ai.slickflow.agent.model.application.port.in.Models;
import ai.slickflow.agent.model.domain.InferenceState.Completion;
import ai.slickflow.agent.model.domain.InferenceState.QualificationReport;
import ai.slickflow.agent.model.domain.InferenceState.Request;
import ai.slickflow.agent.model.domain.ModelFailure;
import ai.slickflow.agent.model.domain.ModelFailure.Code;
import ai.slickflow.agent.model.domain.ModelProfile;
import java.util.UUID;

public final class DisabledModels implements Models {
    @Override public void importProfiles() { throw disabled(); }
    @Override public ModelProfile resolve(UUID id) { throw disabled(); }
    @Override public Completion complete(UUID id, Request request) { throw disabled(); }
    @Override public Completion completePinned(UUID id, String fingerprint, Request request) { throw disabled(); }
    @Override public QualificationReport qualify(UUID id) { throw disabled(); }
    private ModelFailure disabled() { return new ModelFailure(Code.DISABLED); }
}
