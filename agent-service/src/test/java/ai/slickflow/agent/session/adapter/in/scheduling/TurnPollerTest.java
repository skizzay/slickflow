package ai.slickflow.agent.session.adapter.in.scheduling;

import ai.slickflow.agent.session.application.port.in.DispatchTurns;
import ai.slickflow.agent.session.domain.AgentState.Conflict;
import ai.slickflow.agent.session.domain.AgentState.Unavailable;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TurnPollerTest {
    @Mock DispatchTurns turns;
    @InjectMocks TurnPoller poller;

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void transientFailureDoesNotPreventTheNextPoll(boolean storageUnavailable) {
        // Arrange
        when(turns.dispatchOnce()).thenThrow(storageUnavailable ? new Unavailable() : new Conflict()).thenReturn(true);

        // Act
        var failure = catchThrowable(() -> {
            poller.poll();
            poller.poll();
        });

        // Assert
        assertThat(failure).isNull();
        verify(turns, times(2)).dispatchOnce();
    }
}
