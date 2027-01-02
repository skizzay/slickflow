package ai.slickflow.agent.session.application.port.out;

import ai.slickflow.agent.session.domain.ApiState.Created;
import ai.slickflow.agent.session.domain.ApiState.SessionView;
import ai.slickflow.agent.session.domain.AgentState.Checkpoint;
import ai.slickflow.agent.session.domain.AgentState.Event;
import ai.slickflow.agent.session.domain.AgentState.Profile;
import ai.slickflow.agent.session.domain.AgentState.Run;
import ai.slickflow.agent.session.domain.AgentState.Session;
import ai.slickflow.agent.session.domain.AgentState.StartRun;
import ai.slickflow.agent.session.domain.AgentState.Submission;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Operations require TransactionBoundary; row locks survive until commit. */
public interface AgentStore {
    void create(Session session);
    Created createWithReceipt(Session candidate, UUID key, String digest);
    void install(Profile profile);
    Session session(UUID id);
    SessionView view(UUID sessionId);
    Run run(UUID sessionId, UUID runId);
    Optional<Run> findRun(UUID runId);
    Optional<UUID> currentRun(UUID sessionId);
    List<Event> events(UUID sessionId, long after, int limit);
    Submission submit(StartRun command);
    Submission submit(StartRun command, long expectedSessionVersion);
    Optional<Submission> replay(StartRun command);
    Run checkpoint(Checkpoint command);
}
