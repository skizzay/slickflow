package ai.slickflow.agent.session.application.port.in;

import ai.slickflow.agent.session.domain.AgentState.Checkpoint;
import ai.slickflow.agent.session.domain.AgentState.Event;
import ai.slickflow.agent.session.domain.AgentState.Profile;
import ai.slickflow.agent.session.domain.AgentState.Run;
import ai.slickflow.agent.session.domain.AgentState.Session;
import ai.slickflow.agent.session.domain.AgentState.StartRun;
import ai.slickflow.agent.session.domain.AgentState.Submission;
import java.util.List;
import java.util.UUID;

/** Trusted internal persistence use cases; no remote authority or execution is granted. */
public interface AgentSessions {
    void create(Session session);
    void install(Profile profile);
    Session session(UUID id);
    Run run(UUID sessionId, UUID runId);
    List<Event> events(UUID sessionId, long after, int limit);
    Submission submit(StartRun command);
    Run checkpoint(Checkpoint command);
}
