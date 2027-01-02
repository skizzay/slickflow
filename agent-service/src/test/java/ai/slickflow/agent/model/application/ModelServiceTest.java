package ai.slickflow.agent.model.application;

import ai.slickflow.agent.model.ModelFixtures;
import ai.slickflow.agent.model.application.port.out.DeploymentManifests;
import ai.slickflow.agent.model.application.port.out.InferenceGateway;
import ai.slickflow.agent.model.application.port.out.ProfileStore;
import ai.slickflow.agent.model.application.port.out.RegistrySource;
import ai.slickflow.agent.model.domain.InferenceState.Completion;
import ai.slickflow.agent.model.domain.InferenceState.Message;
import ai.slickflow.agent.model.domain.InferenceState.QualificationReport;
import ai.slickflow.agent.model.domain.InferenceState.Request;
import ai.slickflow.agent.model.domain.InferenceState.Role;
import ai.slickflow.agent.model.domain.InferenceState.Usage;
import ai.slickflow.agent.model.domain.ModelFailure;
import ai.slickflow.agent.model.domain.ModelFailure.Code;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ModelServiceTest {
    @Mock private RegistrySource registry;
    @Mock private ProfileStore store;
    @Mock private DeploymentManifests manifests;
    @Mock private InferenceGateway gateway;
    @InjectMocks private ModelService models;

    @Test
    void importsTheValidatedBatchWithoutContactingInferenceOrQualifyingAnything() {
        // Arrange
        var profiles = List.of(ModelFixtures.profile());
        when(registry.profiles()).thenReturn(profiles);

        // Act
        models.importProfiles();

        // Assert
        verify(store).installAll(profiles);
        verifyNoInteractions(manifests, gateway);
    }

    @Test
    void missingProfileDoesNotFallBackToAnotherModel() {
        // Arrange
        var id = UUID.randomUUID();
        when(store.find(id)).thenReturn(Optional.empty());

        // Act
        var failure = catchThrowable(() -> models.complete(id, request()));

        // Assert
        assertCode(failure, Code.NOT_FOUND);
        verify(store).find(id);
        verifyNoInteractions(manifests, gateway, registry);
    }

    @Test
    void unapprovedDeploymentCannotReachInference() {
        // Arrange
        var profile = ModelFixtures.profile();
        when(store.find(profile.id())).thenReturn(Optional.of(profile));
        when(manifests.find(profile.id())).thenReturn(Optional.of(ModelFixtures.manifest(profile, false)));

        // Act
        var failure = catchThrowable(() -> models.complete(profile.id(), request()));

        // Assert
        assertCode(failure, Code.UNQUALIFIED);
        verifyNoInteractions(gateway);
    }

    @Test
    void onlyTheResolvedPinnedProfileIsPassedToInference() {
        // Arrange
        var profile = ModelFixtures.profile();
        var request = request();
        var completion = new Completion("fixture response", List.of(), new Usage(10, 3));
        when(store.find(profile.id())).thenReturn(Optional.of(profile));
        when(manifests.find(profile.id())).thenReturn(Optional.of(ModelFixtures.manifest(profile, true)));
        when(gateway.complete(profile, request)).thenReturn(completion);

        // Act
        var result = models.complete(profile.id(), request);

        // Assert
        assertThat(result).isSameAs(completion);
        verify(gateway).complete(profile, request);
        verifyNoInteractions(registry);
    }

    @Test
    void mismatchedFingerprintCannotSendAPinnedRequest() {
        // Arrange
        var profile = ModelFixtures.profile();
        when(store.find(profile.id())).thenReturn(Optional.of(profile));
        when(manifests.find(profile.id())).thenReturn(Optional.of(ModelFixtures.manifest(profile, true)));

        // Act
        var failure = catchThrowable(() -> models.completePinned(profile.id(), "f".repeat(64), request()));

        // Assert
        assertCode(failure, Code.INCOMPATIBLE);
        verify(store).find(profile.id());
        verifyNoInteractions(gateway);
    }

    @Test
    void pinnedLookupFailureIsClassifiedAsPreflight() {
        // Arrange
        var id = UUID.randomUUID();
        when(store.find(id)).thenThrow(new ModelFailure(Code.UNAVAILABLE));

        // Act
        var failure = catchThrowable(() -> models.completePinned(id, "f".repeat(64), request()));

        // Assert
        assertCode(failure, Code.PREFLIGHT_UNAVAILABLE);
        verifyNoInteractions(gateway);
    }

    @Test
    void optInQualificationAllowsUnapprovedPinsButCannotApproveOrRewriteThem() {
        // Arrange
        var profile = ModelFixtures.profile();
        var manifest = ModelFixtures.manifest(profile, false);
        var report = new QualificationReport(profile.id(), profile.fingerprint(), manifest.endpointFingerprint(), true, true, true);
        when(store.find(profile.id())).thenReturn(Optional.of(profile));
        when(manifests.find(profile.id())).thenReturn(Optional.of(manifest));
        when(gateway.qualify(profile)).thenReturn(report);

        // Act
        var result = models.qualify(profile.id());

        // Assert
        assertThat(result).isSameAs(report);
        assertThat(manifest.approved()).isFalse();
        verify(gateway).qualify(profile);
        verifyNoInteractions(registry);
    }

    @Test
    void gatewayTimeoutPropagatesWithoutRetryOrModelSubstitution() {
        // Arrange
        var profile = ModelFixtures.profile();
        var request = request();
        when(store.find(profile.id())).thenReturn(Optional.of(profile));
        when(manifests.find(profile.id())).thenReturn(Optional.of(ModelFixtures.manifest(profile, true)));
        when(gateway.complete(profile, request)).thenThrow(new ModelFailure(Code.TIMEOUT));

        // Act
        var failure = catchThrowable(() -> models.complete(profile.id(), request));

        // Assert
        assertCode(failure, Code.TIMEOUT);
        verify(gateway).complete(profile, request);
        verifyNoInteractions(registry);
    }

    private Request request() { return new Request(List.of(new Message(Role.USER, "synthetic fixture")), List.of(), false); }
    private void assertCode(Throwable failure, Code code) {
        assertThat(failure).isInstanceOf(ModelFailure.class);
        assertThat(((ModelFailure) failure).code()).isEqualTo(code);
    }
}
