package ai.slickflow.agent.session.application.port.in;

import ai.slickflow.agent.session.domain.AgentState.Run;
import ai.slickflow.agent.session.domain.RunControl.Accepted;
import ai.slickflow.agent.session.domain.RunControl.Request;
import ai.slickflow.agent.session.domain.ApiState.Caller;
import ai.slickflow.agent.session.domain.ApiState.Created;
import ai.slickflow.agent.session.domain.ApiState.HistoryPage;
import ai.slickflow.agent.session.domain.ApiState.PublicProfile;
import ai.slickflow.agent.session.domain.ApiState.SessionView;
import ai.slickflow.agent.session.domain.ApiState.Submitted;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public interface ManageSessions {
    Created create(Caller caller, UUID projectId, String title, UUID key);
    SessionView session(Caller caller, UUID sessionId);
    HistoryPage history(Caller caller, UUID sessionId, long after, int limit);
    Submitted submit(Caller caller, UUID sessionId, UUID profileId, Map<String, String> input, UUID key, long expectedSessionVersion);
    Run run(Caller caller, UUID runId);
    Accepted control(Caller caller, Request request);
    List<PublicProfile> profiles(Caller caller, UUID projectId);
}
