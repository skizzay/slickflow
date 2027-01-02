package ai.slickflow.agent.model.application;

import ai.slickflow.agent.model.application.port.in.Models;
import ai.slickflow.agent.model.application.port.out.DeploymentManifests;
import ai.slickflow.agent.model.application.port.out.InferenceGateway;
import ai.slickflow.agent.model.application.port.out.ProfileStore;
import ai.slickflow.agent.model.application.port.out.RegistrySource;
import ai.slickflow.agent.model.domain.InferenceState.Completion;
import ai.slickflow.agent.model.domain.InferenceState.QualificationReport;
import ai.slickflow.agent.model.domain.InferenceState.Request;
import ai.slickflow.agent.model.domain.ModelFailure;
import ai.slickflow.agent.model.domain.ModelFailure.Code;
import ai.slickflow.agent.model.domain.ModelPolicy;
import ai.slickflow.agent.model.domain.ModelProfile;
import java.util.UUID;

public final class ModelService implements Models {
    private final RegistrySource registry;
    private final ProfileStore store;
    private final DeploymentManifests manifests;
    private final InferenceGateway gateway;

    public ModelService(RegistrySource registry, ProfileStore store, DeploymentManifests manifests, InferenceGateway gateway) {
        this.registry = registry; this.store = store; this.manifests = manifests; this.gateway = gateway;
    }
    @Override public void importProfiles() { store.installAll(registry.profiles()); }
    @Override public ModelProfile resolve(UUID id) {
        var profile = stored(id);
        ModelPolicy.require(profile, manifests.find(id).orElseThrow(() -> new ModelFailure(Code.UNQUALIFIED)), true);
        return profile;
    }
    @Override public Completion complete(UUID id, Request request) {
        return complete(resolve(id), request);
    }

    @Override public Completion completePinned(UUID id, String fingerprint, Request request) {
        ModelProfile profile;
        try {
            profile = resolve(id);
        } catch (ModelFailure failure) {
            if (failure.code() != Code.UNAVAILABLE) throw failure;
            throw new ModelFailure(Code.PREFLIGHT_UNAVAILABLE);
        }
        if (!profile.fingerprint().equals(fingerprint)) throw new ModelFailure(Code.INCOMPATIBLE);
        return complete(profile, request);
    }

    private Completion complete(ModelProfile profile, Request request) {
        if (request == null) throw new ModelFailure(Code.INVALID_REQUEST);
        if ((!request.tools().isEmpty() && !profile.capabilities().toolCalling())
                || (request.jsonObject() && !profile.capabilities().jsonObject())) throw new ModelFailure(Code.INCOMPATIBLE);
        return gateway.complete(profile, request);
    }
    @Override public QualificationReport qualify(UUID id) {
        var profile = stored(id);
        ModelPolicy.require(profile, manifests.find(id).orElseThrow(() -> new ModelFailure(Code.UNQUALIFIED)), false);
        return gateway.qualify(profile);
    }
    private ModelProfile stored(UUID id) {
        if (id == null) throw new ModelFailure(Code.INVALID_REQUEST);
        return store.find(id).orElseThrow(() -> new ModelFailure(Code.NOT_FOUND));
    }
}
