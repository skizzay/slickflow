package ai.slickflow.agent.session.adapter.out.model;

import ai.slickflow.agent.model.application.port.in.Models;
import ai.slickflow.agent.model.domain.ModelFailure;
import ai.slickflow.agent.model.domain.ModelProfile;
import ai.slickflow.agent.session.application.port.out.ModelPins;
import ai.slickflow.agent.session.domain.ApiFailure;
import ai.slickflow.agent.session.domain.ApiFailure.Code;
import ai.slickflow.agent.session.domain.ApiState.PublicProfile;
import java.util.Optional;
import java.util.UUID;

/** Only safe profile metadata crosses the feature boundary; no inference method is called. */
public final class ModelsModelPins implements ModelPins {
    private final Models models;
    public ModelsModelPins(Models models) { this.models = models; }
    @Override public PublicProfile resolve(UUID id) {
        try { return view(id, models.resolve(id)); }
        catch (ModelFailure failure) { throw new ApiFailure(Code.MODEL_UNAVAILABLE); }
    }
    @Override public Optional<PublicProfile> visible(UUID id) {
        try { return Optional.of(view(id, models.resolve(id))); }
        catch (ModelFailure failure) {
            return switch (failure.code()) {
                case NOT_FOUND, UNQUALIFIED, INCOMPATIBLE -> Optional.empty();
                default -> throw new ApiFailure(Code.MODEL_UNAVAILABLE);
            };
        }
    }
    private PublicProfile view(UUID id, ModelProfile profile) {
        if (profile == null || !profile.id().equals(id)) throw new ApiFailure(Code.MODEL_UNAVAILABLE);
        return new PublicProfile(profile.id(), profile.key(), profile.revision(),
                profile.capabilities().toolCalling(), profile.capabilities().jsonObject());
    }
}
