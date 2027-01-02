package ai.slickflow.agent.model.domain;

import ai.slickflow.agent.model.ModelFixtures;
import ai.slickflow.agent.model.domain.InferenceState.ArgumentType;
import ai.slickflow.agent.model.domain.InferenceState.Completion;
import ai.slickflow.agent.model.domain.InferenceState.Message;
import ai.slickflow.agent.model.domain.InferenceState.Request;
import ai.slickflow.agent.model.domain.InferenceState.Role;
import ai.slickflow.agent.model.domain.InferenceState.ToolDefinition;
import ai.slickflow.agent.model.domain.InferenceState.Usage;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

class InferenceStateTest {
    @Test
    void privatePayloadsDoNotAppearInDiagnosticRepresentations() {
        // Arrange
        var message = new Message(Role.USER, "synthetic-private-input");
        var request = new Request(List.of(message), List.of(), false);
        var completion = new Completion("synthetic-private-output", List.of(), new Usage(10, 3));

        // Act
        var descriptions = List.of(message.toString(), request.toString(), completion.toString());

        // Assert
        assertThat(descriptions).allSatisfy(value -> assertThat(value).doesNotContain("private-input", "private-output"));
    }

    @Test
    void duplicateToolsCannotAmbiguouslySelectDifferentSchemas() {
        // Arrange
        var first = new ToolDefinition("read_fixture", "fixture", Map.of("path", ArgumentType.STRING), Set.of("path"));
        var second = new ToolDefinition("read_fixture", "fixture", Map.of("count", ArgumentType.INTEGER), Set.of());

        // Act
        var failure = catchThrowable(() -> new Request(List.of(new Message(Role.USER, "fixture")), List.of(first, second), false));

        // Assert
        assertThat(failure).isInstanceOf(ModelFailure.class);
    }

    @ParameterizedTest
    @CsvSource({"255,1,1024,1024,1,100", "256,256,1024,1024,1,100", "256,1,1023,1024,1,100",
            "256,1,1024,1023,1,100", "256,1,1024,1024,17,100", "256,1,1024,1024,1,99"})
    void rejectsUnboundedOrInconsistentProfileLimits(int context, int output, int request, int response, int concurrency, int timeout) {
        // Arrange: parameters identify a limit outside the supported adapter contract.

        // Act
        var failure = catchThrowable(() -> new ModelProfile.Limits(context, output, request, response, concurrency, timeout));

        // Assert
        assertThat(failure).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aSecretReferenceCannotNameAnUnrelatedCredential() {
        // Arrange
        var profile = ModelFixtures.profile();

        // Act
        var failure = catchThrowable(() -> new ModelProfile(profile.id(), profile.key(), profile.revision(), profile.endpointAlias(),
                profile.identity(), profile.limits(), profile.generation(), profile.capabilities(), "GITHUB_TOKEN"));

        // Assert
        assertThat(failure).isInstanceOf(IllegalArgumentException.class);
    }
}
