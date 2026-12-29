package ai.slickflow.agent.session.application.port.in;

import ai.slickflow.agent.session.domain.AgentState.Run;
import ai.slickflow.agent.session.domain.ApiState.Caller;
import ai.slickflow.agent.session.domain.ApiState.Created;
import ai.slickflow.agent.session.domain.ApiState.PublicProfile;
import ai.slickflow.agent.session.domain.ApiState.SessionView;
import ai.slickflow.agent.session.domain.ApiState.Submitted;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public interface ManageSessions {
    Created create(Caller caller, UUID projectId, String title, UUID key);
    SessionView session(Caller caller, UUID sessionId);
    Submitted submit(Caller caller, UUID sessionId, UUID profileId, Map<String, String> input, UUID key, long expectedSessionVersion);
    Run run(Caller caller, UUID runId);
    List<PublicProfile> profiles(Caller caller, UUID projectId);
}
