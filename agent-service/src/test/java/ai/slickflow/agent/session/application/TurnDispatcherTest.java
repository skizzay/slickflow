package ai.slickflow.agent.session.application;

import ai.slickflow.agent.session.application.port.out.TransactionBoundary;
import ai.slickflow.agent.session.application.port.out.WorkspaceReadiness;
import ai.slickflow.agent.session.application.port.out.TurnInference;
import ai.slickflow.agent.session.application.port.out.TurnStore;
import ai.slickflow.agent.session.domain.AgentState.Run;
import ai.slickflow.agent.session.domain.AgentState.Unavailable;
import ai.slickflow.agent.session.domain.ApiFailure;
import ai.slickflow.agent.session.domain.AgentState.RunStatus;
import ai.slickflow.agent.session.domain.TurnExecution.Claim;
import ai.slickflow.agent.session.domain.TurnExecution.Context;
import ai.slickflow.agent.session.domain.TurnExecution.Failure;
import ai.slickflow.agent.session.domain.TurnExecution.Intent;
import ai.slickflow.agent.session.domain.TurnExecution.Output;
import ai.slickflow.agent.session.domain.TurnExecution.PriorTurn;
import ai.slickflow.agent.session.domain.TurnExecution.Profile;
import ai.slickflow.agent.session.domain.TurnExecution.Rejected;
import ai.slickflow.agent.session.domain.TurnExecution.Role;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Captor;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TurnDispatcherTest {
    @Mock TurnStore store;
    @Captor ArgumentCaptor<Intent> intent;
    @Mock TurnInference inference;
    @Mock WorkspaceReadiness workspaces;
    @Spy InlineTransactions transactions = new InlineTransactions();
    private final UUID owner = UUID.randomUUID();
    private final UUID pinnedId = UUID.randomUUID();
    private final Claim claim = new Claim(new Run(UUID.randomUUID(), UUID.randomUUID(), pinnedId,
            1, 1, RunStatus.RUNNING, "INFER", 1), owner, 4, Instant.now().plusSeconds(150));
    private final Profile profile = new Profile(pinnedId, "a".repeat(64), 4096, 64, 500);

    @Test
    void dispatchRefusesToCallModelWhenThereIsInsufficientLeaseTime() {
        // Arrange
        givenClaim();
        when(inference.resolve(pinnedId)).thenReturn(profile);
        when(store.prepare(eq(claim), any())).thenReturn(false);
        var dispatcher = new TurnDispatcher(store, transactions, inference, owner, workspaces);

        // Act
        var dispatched = dispatcher.dispatchOnce();

        // Assert
        assertThat(dispatched).isTrue();
        verify(store).fail(claim, Failure.WALL_TIME_BUDGET);
        verify(inference, never()).complete(any(), anyLong());
    }

    @Test
    void dispatchRejectsAProviderToolCallAndKeepsInferenceOutsideTransactions() {
        // Arrange
        givenClaim();
        when(inference.resolve(pinnedId)).thenAnswer(call -> {
            assertThat(transactions.active).isFalse();
            return profile;
        });
        when(store.prepare(eq(claim), any())).thenAnswer(call -> {
            assertThat(transactions.active).isTrue();
            return true;
        });
        when(inference.complete(any(), anyLong())).thenAnswer(call -> {
            assertThat(transactions.active).isFalse();
            return new Output("partial text", 8, 2, true);
        });
        var dispatcher = new TurnDispatcher(store, transactions, inference, owner, workspaces);

        // Act
        dispatcher.dispatchOnce();

        // Assert
        var order = inOrder(store, inference);
        order.verify(store).prepare(eq(claim), any());
        order.verify(inference).complete(any(), anyLong());
        order.verify(store).fail(claim, Failure.INVALID_OUTPUT);
        verify(store, never()).succeed(any(), any(), any());
    }

    @Test
    void idlePollDoesNotLoadContextOrContactProvider() {
        // Arrange
        when(store.claim(owner)).thenReturn(Optional.empty());
        var dispatcher = new TurnDispatcher(store, transactions, inference, owner, workspaces);

        // Act
        var dispatched = dispatcher.dispatchOnce();

        // Assert
        assertThat(dispatched).isFalse();
        verify(store, never()).context(any());
        verifyNoInteractions(inference);
    }

    @ParameterizedTest
    @MethodSource("invalidInputs")
    void invalidInputIsRecordedBeforeModelResolution(String input, Failure failure) {
        // Arrange
        when(store.claim(owner)).thenReturn(Optional.of(claim));
        when(store.context(claim)).thenReturn(new Context(input, List.of()));
        var dispatcher = new TurnDispatcher(store, transactions, inference, owner, workspaces);

        // Act
        dispatcher.dispatchOnce();

        // Assert
        verify(store).fail(claim, failure);
        verify(store, never()).prepare(any(), any());
        verifyNoInteractions(inference);
    }

    @Test
    void unavailableModelFailsWithoutPreparingAnInferenceStep() {
        // Arrange
        givenClaim();
        when(inference.resolve(pinnedId)).thenThrow(new Rejected(Failure.MODEL_UNAVAILABLE));
        var dispatcher = new TurnDispatcher(store, transactions, inference, owner, workspaces);

        // Act
        dispatcher.dispatchOnce();

        // Assert
        verify(store).fail(claim, Failure.MODEL_UNAVAILABLE);
        verify(store, never()).prepare(any(), any());
        verify(inference, never()).complete(any(), anyLong());
    }

    @Test
    void unexpectedProfileIdentityCannotReplaceThePinnedProfile() {
        // Arrange
        givenClaim();
        when(inference.resolve(pinnedId)).thenReturn(new Profile(UUID.randomUUID(), profile.fingerprint(), 4096, 64, 500));
        var dispatcher = new TurnDispatcher(store, transactions, inference, owner, workspaces);

        // Act
        dispatcher.dispatchOnce();

        // Assert
        verify(store).fail(claim, Failure.MODEL_UNAVAILABLE);
        verify(store, never()).prepare(any(), any());
        verify(inference, never()).complete(any(), anyLong());
    }

    @ParameterizedTest
    @MethodSource("invalidOutputs")
    void invalidProviderOutputCannotReachSuccessCheckpoint(Output output, Failure failure) {
        // Arrange
        givenClaim();
        when(inference.resolve(pinnedId)).thenReturn(profile);
        when(store.prepare(eq(claim), any())).thenReturn(true);
        when(inference.complete(any(), anyLong())).thenReturn(output);
        var dispatcher = new TurnDispatcher(store, transactions, inference, owner, workspaces);

        // Act
        dispatcher.dispatchOnce();

        // Assert
        verify(store).fail(claim, failure);
        verify(store, never()).succeed(any(), any(), any());
    }

    @Test
    void historyStopsAtTheFirstPairThatDoesNotFitAndKeepsNewerPairsIntact() {
        // Arrange
        when(store.claim(owner)).thenReturn(Optional.of(claim));
        when(store.context(claim)).thenReturn(new Context("current request", List.of(
                new PriorTurn("recent user", "recent assistant"),
                new PriorTurn("x".repeat(32768), "y".repeat(32768)),
                new PriorTurn("older user", "older assistant"))));
        when(inference.resolve(pinnedId)).thenReturn(profile);
        when(store.prepare(eq(claim), any())).thenReturn(true);
        var output = new Output("answer", 8, 2, false);
        when(inference.complete(any(), anyLong())).thenReturn(output);
        var dispatcher = new TurnDispatcher(store, transactions, inference, owner, workspaces);

        // Act
        dispatcher.dispatchOnce();

        // Assert
        verify(store).prepare(eq(claim), intent.capture());
        assertThat(intent.getValue().messages()).extracting(message -> message.role())
                .containsExactly(Role.SYSTEM, Role.USER, Role.ASSISTANT, Role.USER);
        assertThat(intent.getValue().messages().stream().skip(1).map(message -> message.content()))
                .containsExactly("recent user", "recent assistant", "current request");
        verify(store).succeed(claim, intent.getValue(), output);
    }

    private static Stream<Arguments> invalidInputs() {
        return Stream.of(Arguments.of(" ", Failure.EMPTY_INPUT),
                Arguments.of("x".repeat(65536), Failure.INPUT_BUDGET));
    }

    private static Stream<Arguments> invalidOutputs() {
        return Stream.of(
                Arguments.of(new Output("answer", -1, 2, false), Failure.TOKEN_BUDGET),
                Arguments.of(new Output("answer", 8, -1, false), Failure.TOKEN_BUDGET),
                Arguments.of(new Output("answer", 4097, 1, false), Failure.TOKEN_BUDGET),
                Arguments.of(new Output("answer", 8, 65, false), Failure.TOKEN_BUDGET),
                Arguments.of(new Output("answer", 4096, 1, false), Failure.TOKEN_BUDGET),
                Arguments.of(new Output(null, 8, 2, false), Failure.INVALID_OUTPUT),
                Arguments.of(new Output(" ", 8, 2, false), Failure.INVALID_OUTPUT),
                Arguments.of(new Output("x".repeat(16385), 8, 2, false), Failure.INVALID_OUTPUT),
                Arguments.of(new Output("invalid" + (char) 0, 8, 2, false), Failure.INVALID_OUTPUT),
                Arguments.of(new Output(String.valueOf((char) 0xd800), 8, 2, false), Failure.INVALID_OUTPUT));
    }

    @Test
    void unavailableWorkspaceBlocksPreparationAndProviderCalls() {
        // Arrange
        when(store.claim(owner)).thenReturn(Optional.of(claim));
        doThrow(new ApiFailure(ApiFailure.Code.WORKSPACE_UNVERIFIED)).when(workspaces).verify(claim.run().id());
        var dispatcher = new TurnDispatcher(store, transactions, inference, owner, workspaces);

        // Act
        var dispatched = dispatcher.dispatchOnce();

        // Assert
        assertThat(dispatched).isTrue();
        verify(store).fail(claim, Failure.WORKSPACE_UNVERIFIED);
        verify(store, never()).context(any());
        verifyNoInteractions(inference);
    }

    @Test
    void storageOutageDefersDispatchWithoutRecordingAWorkspaceMismatch() {
        // Arrange
        when(store.claim(owner)).thenReturn(Optional.of(claim));
        var unavailable = new ApiFailure(ApiFailure.Code.STORAGE_UNAVAILABLE);
        doThrow(unavailable).when(workspaces).verify(claim.run().id());
        var dispatcher = new TurnDispatcher(store, transactions, inference, owner, workspaces);

        // Act
        var failed = catchThrowable(dispatcher::dispatchOnce);

        // Assert
        assertThat(failed).isInstanceOf(Unavailable.class).hasCause(unavailable);
        verify(store, never()).fail(any(), any());
        verifyNoInteractions(inference);
    }

    private void givenClaim() {
        when(store.claim(owner)).thenReturn(Optional.of(claim));
        when(store.context(claim)).thenReturn(new Context("Synthetic question", List.of()));
    }

    static class InlineTransactions implements TransactionBoundary {
        boolean active;
        @Override public <T> T required(Supplier<T> action) {
            active = true;
            try { return action.get(); }
            finally { active = false; }
        }
    }
}
