package ai.slickflow.agent.model;

import ai.slickflow.agent.model.domain.DeploymentManifest;
import ai.slickflow.agent.model.domain.ModelDigests;
import ai.slickflow.agent.model.domain.ModelProfile;
import ai.slickflow.agent.model.domain.ModelProfile.Capabilities;
import ai.slickflow.agent.model.domain.ModelProfile.Generation;
import ai.slickflow.agent.model.domain.ModelProfile.Identity;
import ai.slickflow.agent.model.domain.ModelProfile.Limits;
import java.util.List;
import java.util.UUID;

/** Synthetic values for isolated tests; never owner/live qualification evidence. */
public final class ModelFixtures {
    private ModelFixtures() {}
    public static ModelProfile profile() {
        return new ModelProfile(UUID.fromString("00000000-0000-0000-0000-000000000183"), "fixture-model", 1, "fixture",
                new Identity("fixture-model", "a".repeat(64), "Q4_K_M", List.of(), "fixture-build",
                        "b".repeat(64), "openai-chat-v1"),
                new Limits(4096, 64, 32768, 32768, 1, 500),
                new Generation(0, 1, 1, List.of()), new Capabilities(true, true), "");
    }
    public static DeploymentManifest manifest(ModelProfile profile, boolean approved) {
        return new DeploymentManifest(profile.id(), profile.fingerprint(), profile.endpointAlias(),
                ModelDigests.sha256("https://models.invalid"), profile.identity(), profile.capabilities(),
                approved, approved ? "synthetic-test-stub-not-live-evidence" : "");
    }
}
