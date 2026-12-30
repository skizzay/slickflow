package ai.slickflow.agent.session.application;

import ai.slickflow.agent.session.application.port.out.TransactionBoundary;
import ai.slickflow.agent.session.application.port.out.TurnInference;
import ai.slickflow.agent.session.application.port.out.TurnStore;
import ai.slickflow.agent.session.domain.AgentState.Run;
import ai.slickflow.agent.session.domain.AgentState.RunStatus;
import ai.slickflow.agent.session.domain.TurnExecution.Claim;
import ai.slickflow.agent.session.domain.TurnExecution.Context;
import ai.slickflow.agent.session.domain.TurnExecution.Failure;
import ai.slickflow.agent.session.domain.TurnExecution.Output;
import ai.slickflow.agent.session.domain.TurnExecution.Profile;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TurnDispatcherTest {
    @Mock TurnStore store;
    @Mock TurnInference inference;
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
        var dispatcher = new TurnDispatcher(store, transactions, inference, owner);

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
        var dispatcher = new TurnDispatcher(store, transactions, inference, owner);

        // Act
        dispatcher.dispatchOnce();

        // Assert
        var order = inOrder(store, inference);
        order.verify(store).prepare(eq(claim), any());
        order.verify(inference).complete(any(), anyLong());
        order.verify(store).fail(claim, Failure.INVALID_OUTPUT);
        verify(store, never()).succeed(any(), any(), any());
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
