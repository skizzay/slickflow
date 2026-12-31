package ai.slickflow.agent.session.domain;

import ai.slickflow.agent.session.domain.AgentState.Conflict;
import ai.slickflow.agent.session.domain.AgentState.RunStatus;
import ai.slickflow.agent.session.domain.RunControl.Action;
import ai.slickflow.agent.session.domain.RunControl.Request;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

class RunControlTest {
    @ParameterizedTest
    @MethodSource("forbidden")
    void invalidTransitionDoesNotReturnACommand(Action action, RunStatus status) {
        // Arrange
        var initialStatus = status;

        // Act
        var failure = catchThrowable(() -> RunControl.decide(action, initialStatus));

        // Assert
        assertThat(failure).isInstanceOf(Conflict.class);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void refusesNegativeVersionsAndProfileChangesOnPause(boolean negative) {
        // Arrange
        var action = negative ? Action.RESUME : Action.PAUSE;
        var runId = UUID.randomUUID();
        var key = UUID.randomUUID();
        var profile = UUID.randomUUID();
        long version = negative ? -1 : 0;

        // Act
        var failure = catchThrowable(() -> new Request(runId, action, profile, key, version));

        // Assert
        assertThat(failure).isInstanceOf(IllegalArgumentException.class);
    }

    private static Stream<Arguments> forbidden() {
        return Stream.of(Arguments.of(Action.PAUSE, RunStatus.PAUSED), Arguments.of(Action.CANCEL, RunStatus.SUCCEEDED),
                Arguments.of(Action.RESUME, RunStatus.RECONCILING));
    }
}
