package ai.slickflow.agent.session.domain;

import ai.slickflow.agent.session.domain.AgentState.Checkpoint;
import ai.slickflow.agent.session.domain.AgentState.Profile;
import ai.slickflow.agent.session.domain.AgentState.RunStatus;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

class AgentStateTest {
    @Test
    void defensivelyCopiesProfileConfiguration() {
        // Arrange
        var input = new HashMap<>(Map.of("endpointAlias", "fixture"));
        var profile = new Profile(UUID.randomUUID(), "fixture", 1, input, "a".repeat(64));

        // Act
        input.put("endpointAlias", "changed");

        // Assert
        assertThat(profile.configuration()).containsEntry("endpointAlias", "fixture");
    }

    @Test
    void profileConfigurationCannotBeModifiedThroughItsAccessor() {
        // Arrange
        var profile = new Profile(UUID.randomUUID(), "fixture", 1, Map.of(), "a".repeat(64));

        // Act
        var failure = catchThrowable(() -> profile.configuration().put("extra", "value"));

        // Assert
        assertThat(failure).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void rejectsUnboundedConfigurationValues() {
        // Arrange
        var input = Map.of("huge", "x".repeat(16385));

        // Act
        var failure = catchThrowable(() -> new Profile(UUID.randomUUID(), "fixture", 1, input, "a".repeat(64)));

        // Assert
        assertThat(failure).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"bad", "", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"})
    void rejectsMalformedProfileDigest(String digest) {
        // Arrange
        var id = UUID.randomUUID();

        // Act
        var failure = catchThrowable(() -> new Profile(id, "fixture", 1, Map.of(), digest));

        // Assert
        assertThat(failure).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void checkpointStringRepresentationRedactsPayload() {
        // Arrange
        var checkpoint = new Checkpoint(UUID.randomUUID(), UUID.randomUUID(), 0, RunStatus.QUEUED,
                "PREPARE_CONTEXT", "CHECKPOINT", Map.of("private", "content"));

        // Act
        var description = checkpoint.toString();

        // Assert
        assertThat(description).doesNotContain("private", "content");
    }
}
