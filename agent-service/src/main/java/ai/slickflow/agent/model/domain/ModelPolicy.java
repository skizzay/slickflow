package ai.slickflow.agent.model.domain;

import ai.slickflow.agent.model.domain.ModelFailure.Code;

public final class ModelPolicy {
    private ModelPolicy() {}
    public static void require(ModelProfile profile, DeploymentManifest manifest, boolean requireApproval) {
        if (manifest == null || !profile.id().equals(manifest.profileId())
                || !profile.fingerprint().equals(manifest.fingerprint())
                || !profile.endpointAlias().equals(manifest.endpointAlias()) || !profile.identity().equals(manifest.identity()))
            throw new ModelFailure(Code.INCOMPATIBLE);
        if (requireApproval && !manifest.approved()) throw new ModelFailure(Code.UNQUALIFIED);
        if (requireApproval && ((profile.capabilities().toolCalling() && !manifest.capabilities().toolCalling())
                || (profile.capabilities().jsonObject() && !manifest.capabilities().jsonObject())))
            throw new ModelFailure(Code.INCOMPATIBLE);
    }
}
