package ai.slickflow.agent.model.domain;

import ai.slickflow.agent.model.ModelFixtures;
import ai.slickflow.agent.model.domain.ModelFailure.Code;
import ai.slickflow.agent.model.domain.ModelProfile.Capabilities;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

class ModelPolicyTest {
    @ParameterizedTest
    @ValueSource(strings = {"id", "fingerprint", "alias", "identity", "capabilities"})
    void rejectsDeploymentDriftRatherThanTrustingOnlyTheModelName(String field) {
        // Arrange
        var profile = ModelFixtures.profile();
        var known = ModelFixtures.manifest(profile, true);
        var other = ModelFixtures.profile().identity();
        var identity = new ModelProfile.Identity(other.servedModel(), "c".repeat(64), other.quantization(),
                other.adapterSha256(), other.llamaBuild(), other.chatTemplateSha256(), other.toolAdapterVersion());
        var changed = new DeploymentManifest(field.equals("id") ? UUID.randomUUID() : known.profileId(),
                field.equals("fingerprint") ? "d".repeat(64) : known.fingerprint(),
                field.equals("alias") ? "another-route" : known.endpointAlias(), known.endpointFingerprint(),
                field.equals("identity") ? identity : known.identity(),
                field.equals("capabilities") ? new Capabilities(false, false) : known.capabilities(), true, known.evidenceReference());

        // Act
        var failure = catchThrowable(() -> ModelPolicy.require(profile, changed, true));

        // Assert
        assertThat(failure).isInstanceOf(ModelFailure.class);
        assertThat(((ModelFailure) failure).code()).isEqualTo(Code.INCOMPATIBLE);
    }

    @Test
    void profileFingerprintChangesWhenBoundsOrIdentityChange() {
        // Arrange
        var profile = ModelFixtures.profile();
        var changed = new ModelProfile(profile.id(), profile.key(), profile.revision(), profile.endpointAlias(), profile.identity(),
                new ModelProfile.Limits(8192, 64, 32768, 32768, 1, 500), profile.generation(), profile.capabilities(), profile.secretReference());

        // Act
        var first = profile.fingerprint();
        var second = changed.fingerprint();

        // Assert
        assertThat(first).matches("[a-f0-9]{64}").isEqualTo(ModelFixtures.profile().fingerprint());
        assertThat(second).isNotEqualTo(first);
    }

    @Test
    void unapprovedManifestIsOnlyUsableForExplicitProbing() {
        // Arrange
        var profile = ModelFixtures.profile();
        var manifest = ModelFixtures.manifest(profile, false);

        // Act
        var probeFailure = catchThrowable(() -> ModelPolicy.require(profile, manifest, false));
        var executionFailure = catchThrowable(() -> ModelPolicy.require(profile, manifest, true));

        // Assert
        assertThat(probeFailure).isNull();
        assertThat(executionFailure).isInstanceOf(ModelFailure.class);
        assertThat(((ModelFailure) executionFailure).code()).isEqualTo(Code.UNQUALIFIED);
    }
    @Test
    void profileCoreRetainsAnOpaqueProtocolBindingWithoutChoosingAnInferenceAdapter() {
        // Arrange
        var known = ModelFixtures.profile();
        var identity = known.identity();
        var binding = new ModelProfile.Identity(identity.servedModel(), identity.ggufSha256(), identity.quantization(),
                identity.adapterSha256(), identity.llamaBuild(), identity.chatTemplateSha256(), "another-contract-v1");

        // Act
        var profile = new ModelProfile(known.id(), known.key(), known.revision(), known.endpointAlias(), binding,
                known.limits(), known.generation(), known.capabilities(), known.secretReference());

        // Assert
        assertThat(profile.identity().toolAdapterVersion()).isEqualTo("another-contract-v1");
        assertThat(profile.fingerprint()).isNotEqualTo(known.fingerprint());
    }
}
