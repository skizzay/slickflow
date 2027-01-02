package ai.slickflow.agent.config;

import ai.slickflow.agent.artifact.application.port.in.VerifyWorkspace;
import ai.slickflow.agent.artifact.domain.ArtifactState.Failure;
import ai.slickflow.agent.artifact.domain.ArtifactState.Code;
import ai.slickflow.agent.session.domain.ApiFailure;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.doThrow;

@ExtendWith(MockitoExtension.class)
class ArtifactConfigurationTest {
    @Mock VerifyWorkspace workspaces;

    @Test
    void jdbcFailureRetainsItsCauseAndStorageUnavailableClassification() {
        // Arrange
        var run = UUID.randomUUID();
        var cause = new Failure(Code.STORAGE_UNAVAILABLE, new IllegalStateException("synthetic database outage"));
        doThrow(cause).when(workspaces).verifyIfPinned(run);
        var readiness = new ArtifactConfiguration().agentWorkspaceReadiness(workspaces);

        // Act
        var failure = catchThrowable(() -> readiness.verify(run));

        // Assert
        assertThat(failure).hasCause(cause).isInstanceOfSatisfying(ApiFailure.class,
                api -> assertThat(api.code()).isEqualTo(ApiFailure.Code.STORAGE_UNAVAILABLE));
    }
}
