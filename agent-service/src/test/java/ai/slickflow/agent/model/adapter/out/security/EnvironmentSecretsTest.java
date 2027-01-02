package ai.slickflow.agent.model.adapter.out.security;

import ai.slickflow.agent.model.domain.ModelFailure;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class EnvironmentSecretsTest {
    @Mock private Function<String, String> environment;
    @InjectMocks private EnvironmentSecrets secrets;

    @Test
    void emptyReferenceNeedsNoCredentialLookup() {
        // Arrange
        var reference = "";

        // Act
        var value = secrets.resolve(reference);

        // Assert
        assertThat(value).isEmpty();
        verifyNoInteractions(environment);
    }

    @ParameterizedTest
    @ValueSource(strings = {"GITHUB_TOKEN", "AWS_SECRET_ACCESS_KEY", "SLICKFLOW_AGENT_INFERENCE_", "env:OTHER", "https://credentials.invalid"})
    void cannotReadUnrelatedProcessSecrets(String reference) {
        // Arrange: each parameter is outside the inference-specific namespace.

        // Act
        var failure = catchThrowable(() -> secrets.resolve(reference));

        // Assert
        assertThat(failure).isInstanceOf(ModelFailure.class);
        verifyNoInteractions(environment);
    }

    @Test
    void resolvesOnlyTheSelectedScopedReference() {
        // Arrange
        var reference = "SLICKFLOW_AGENT_INFERENCE_FIXTURE";
        when(environment.apply(reference)).thenReturn("synthetic-fixture-value");

        // Act
        var value = secrets.resolve(reference);

        // Assert
        assertThat(value).isEqualTo("synthetic-fixture-value");
        verify(environment).apply(reference);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "contains whitespace", "bad\r\nHeader:value"})
    void rejectsMissingOrHeaderUnsafeValuesWithoutLeakingThem(String value) {
        // Arrange
        var reference = "SLICKFLOW_AGENT_INFERENCE_FIXTURE";
        when(environment.apply(reference)).thenReturn(value);

        // Act
        var failure = catchThrowable(() -> secrets.resolve(reference));

        // Assert
        assertThat(failure).isInstanceOf(ModelFailure.class);
        assertThat(failure.getMessage()).isEqualTo("Model operation failed: UNAVAILABLE");
    }
}
