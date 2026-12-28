package ai.slickflow.agent.session.application;

import ai.slickflow.agent.session.application.port.out.AgentStore;
import ai.slickflow.agent.session.application.port.out.TransactionBoundary;
import ai.slickflow.agent.session.domain.AgentState.Checkpoint;
import ai.slickflow.agent.session.domain.AgentState.Profile;
import ai.slickflow.agent.session.domain.AgentState.RunStatus;
import ai.slickflow.agent.session.domain.AgentState.Session;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class AgentSessionServiceTest {
    @Test
    void rejectsNonemptyOrArchivedNewSessionBeforeOpeningTransaction() {
        var store = mock(AgentStore.class);
        var transactions = mock(TransactionBoundary.class);
        var service = new AgentSessionService(store, transactions);
        for (var session : new Session[] {
                new Session(UUID.randomUUID(), UUID.randomUUID(), "issuer", "subject", "title", "OPEN", 1, 1),
                new Session(UUID.randomUUID(), UUID.randomUUID(), "issuer", "subject", "title", "OPEN", 0, 2),
                new Session(UUID.randomUUID(), UUID.randomUUID(), "issuer", "subject", "title", "ARCHIVED", 0, 1)}) {
            assertThatThrownBy(() -> service.create(session)).isInstanceOf(IllegalArgumentException.class);
        }
        verifyNoInteractions(store, transactions);
    }

    @Test
    void boundsPagesBeforeStorageAndWrapsValidReadsInTransaction() {
        var store = mock(AgentStore.class);
        var transactions = new CountingTransactions();
        var service = new AgentSessionService(store, transactions);
        var id = UUID.randomUUID();
        assertThatThrownBy(() -> service.events(id, -1, 10)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.events(id, 0, 101)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.events(id, 0, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThat(transactions.count).isZero();
        service.events(id, 0, 100);
        assertThat(transactions.count).isEqualTo(1);
        verify(store).events(id, 0, 100);
    }

    @Test
    void payloadsAreDefensivelyCopiedAndRejectUnboundedValues() {
        var input = new HashMap<>(Map.of("endpointAlias", "fixture"));
        var profile = new Profile(UUID.randomUUID(), "fixture", 1, input, "a".repeat(64));
        input.put("endpointAlias", "changed");
        assertThat(profile.configuration()).containsEntry("endpointAlias", "fixture");
        assertThatThrownBy(() -> profile.configuration().put("extra", "value"))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> new Profile(UUID.randomUUID(), "fixture", 1,
                Map.of("huge", "x".repeat(16385)), "a".repeat(64))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Profile(UUID.randomUUID(), "fixture", 1, Map.of(), "bad"))
                .isInstanceOf(IllegalArgumentException.class);
        var checkpoint = new Checkpoint(UUID.randomUUID(), UUID.randomUUID(), 0, RunStatus.QUEUED,
                "PREPARE_CONTEXT", "CHECKPOINT", Map.of("private", "content"));
        assertThat(checkpoint.toString()).doesNotContain("content");
    }

    private static final class CountingTransactions implements TransactionBoundary {
        private int count;
        @Override public <T> T required(Supplier<T> action) { count++; return action.get(); }
    }
}
