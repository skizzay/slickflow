package ai.slickflow.agent.session.adapter.out.model;

import ai.slickflow.agent.model.application.port.in.Models;
import ai.slickflow.agent.model.domain.ModelFailure;
import ai.slickflow.agent.model.domain.ModelProfile;
import ai.slickflow.agent.model.domain.ModelProfile.Capabilities;
import ai.slickflow.agent.model.domain.ModelProfile.Generation;
import ai.slickflow.agent.model.domain.ModelProfile.Identity;
import ai.slickflow.agent.model.domain.ModelProfile.Limits;
import ai.slickflow.agent.session.domain.ApiFailure;
import ai.slickflow.agent.session.domain.ApiFailure.Code;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ModelsModelPinsTest {
    @Mock Models models;
    @InjectMocks ModelsModelPins pins;

    @Test
    void resolvedMetadataContainsOnlyThePublicProfileFieldsAndNeverInvokesInference() {
        // Arrange
        UUID id = UUID.randomUUID();
        var profile = profile(id);
        when(models.resolve(id)).thenReturn(profile);
        // Act
        var visible = pins.resolve(id);
        // Assert
        assertThat(visible.id()).isEqualTo(id);
        assertThat(visible.key()).isEqualTo("fixture");
        assertThat(visible.revision()).isEqualTo(1);
        assertThat(visible.toolCalling()).isFalse();
        assertThat(visible.jsonObject()).isTrue();
        assertThat(visible.getClass().getRecordComponents()).hasSize(5);
        verify(models).resolve(id);
        verifyNoMoreInteractions(models);
    }

    @ParameterizedTest
    @EnumSource(value = ModelFailure.Code.class, names = {"NOT_FOUND", "UNQUALIFIED", "INCOMPATIBLE"})
    void listingOmitsOnlyExplicitlyUnavailableQualifications(ModelFailure.Code failureCode) {
        // Arrange
        UUID id = UUID.randomUUID();
        when(models.resolve(id)).thenThrow(new ModelFailure(failureCode));
        // Act
        var visible = pins.visible(id);
        // Assert
        assertThat(visible).isEmpty();
        verify(models).resolve(id);
        verifyNoMoreInteractions(models);
    }

    @ParameterizedTest
    @EnumSource(value = ModelFailure.Code.class, names = {"DISABLED", "UNAVAILABLE", "TIMEOUT"})
    void listingReportsDisabledOrFailedInfrastructureInsteadOfAnEmptySuccess(ModelFailure.Code failureCode) {
        // Arrange
        UUID id = UUID.randomUUID();
        when(models.resolve(id)).thenThrow(new ModelFailure(failureCode));
        // Act
        Throwable failure = catchThrowable(() -> pins.visible(id));
        // Assert
        assertThat(failure).isInstanceOf(ApiFailure.class).hasNoCause();
        assertThat(((ApiFailure) failure).code()).isEqualTo(Code.MODEL_UNAVAILABLE);
        verify(models).resolve(id);
        verifyNoMoreInteractions(models);
    }

    @ParameterizedTest
    @EnumSource(ModelFailure.Code.class)
    void submissionNeverFallsBackWhenTheSelectedProfileCannotResolve(ModelFailure.Code failureCode) {
        // Arrange
        UUID id = UUID.randomUUID();
        when(models.resolve(id)).thenThrow(new ModelFailure(failureCode));
        // Act
        Throwable failure = catchThrowable(() -> pins.resolve(id));
        // Assert
        assertThat(failure).isInstanceOf(ApiFailure.class).hasNoCause();
        assertThat(((ApiFailure) failure).code()).isEqualTo(Code.MODEL_UNAVAILABLE);
        verify(models).resolve(id);
        verifyNoMoreInteractions(models);
    }

    @Test
    void aDifferentResolvedIdentityCannotSubstituteForTheRequestedProfile() {
        // Arrange
        UUID requested = UUID.randomUUID();
        when(models.resolve(requested)).thenReturn(profile(UUID.randomUUID()));
        // Act
        Throwable failure = catchThrowable(() -> pins.resolve(requested));
        // Assert
        assertThat(failure).isInstanceOf(ApiFailure.class);
        assertThat(((ApiFailure) failure).code()).isEqualTo(Code.MODEL_UNAVAILABLE);
        verify(models).resolve(requested);
        verifyNoMoreInteractions(models);
    }

    private ModelProfile profile(UUID id) {
        return new ModelProfile(id, "fixture", 1, "fixture",
                new Identity("fixture-model", "a".repeat(64), "Q4_K_M", List.of(), "fixture-build", "b".repeat(64), "openai-chat-v1"),
                new Limits(4096, 128, 65536, 65536, 1, 1000), new Generation(0, 1, 0, List.of()),
                new Capabilities(false, true), "SLICKFLOW_AGENT_INFERENCE_FIXTURE_TOKEN");
    }
}
