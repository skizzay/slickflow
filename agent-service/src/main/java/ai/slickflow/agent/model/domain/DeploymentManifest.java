package ai.slickflow.agent.model.domain;

import ai.slickflow.agent.model.domain.ModelProfile.Capabilities;
import ai.slickflow.agent.model.domain.ModelProfile.Identity;
import java.util.UUID;

/** Owner-controlled deployment/qualification attestation; never inferred from a model name. */
public record DeploymentManifest(UUID profileId, String fingerprint, String endpointAlias, String endpointFingerprint,
                                 Identity identity, Capabilities capabilities, boolean approved, String evidenceReference) {
    public DeploymentManifest {
        ModelProfile.require(profileId != null && identity != null && capabilities != null && evidenceReference != null);
        ModelProfile.digest(fingerprint); ModelProfile.digest(endpointFingerprint); ModelProfile.alias(endpointAlias);
        if (approved || !evidenceReference.isEmpty()) ModelProfile.text(evidenceReference, 512);
    }
}
