package ai.slickflow.agent.session.application;

import ai.slickflow.agent.session.application.port.in.AgentSessions;
import ai.slickflow.agent.session.application.port.out.AgentStore;
import ai.slickflow.agent.session.application.port.out.TransactionBoundary;
import ai.slickflow.agent.session.domain.AgentState.Checkpoint;
import ai.slickflow.agent.session.domain.AgentState.Event;
import ai.slickflow.agent.session.domain.AgentState.Profile;
import ai.slickflow.agent.session.domain.AgentState.Run;
import ai.slickflow.agent.session.domain.AgentState.Session;
import ai.slickflow.agent.session.domain.AgentState.StartRun;
import ai.slickflow.agent.session.domain.AgentState.Submission;
import java.util.List;
import java.util.UUID;

public final class AgentSessionService implements AgentSessions {
    private final AgentStore store;
    private final TransactionBoundary transactions;

    public AgentSessionService(AgentStore store, TransactionBoundary transactions) {
        this.store = store;
        this.transactions = transactions;
    }
    @Override public void create(Session session) {
        if (session.version() != 0 || session.nextEventSequence() != 1 || !"OPEN".equals(session.status()))
            throw new IllegalArgumentException("New sessions must be open and empty");
        transactions.required(() -> { store.create(session); return null; });
    }
    @Override public void install(Profile profile) {
        transactions.required(() -> { store.install(profile); return null; });
    }
    @Override public Session session(UUID id) { return transactions.required(() -> store.session(id)); }
    @Override public Run run(UUID sessionId, UUID runId) {
        return transactions.required(() -> store.run(sessionId, runId));
    }
    @Override public List<Event> events(UUID sessionId, long after, int limit) {
        if (after < 0 || limit < 1 || limit > 100) throw new IllegalArgumentException("Invalid event page");
        return transactions.required(() -> store.events(sessionId, after, limit));
    }
    @Override public Submission submit(StartRun command) {
        return transactions.required(() -> store.submit(command));
    }
    @Override public Run checkpoint(Checkpoint command) {
        return transactions.required(() -> store.checkpoint(command));
    }
}
