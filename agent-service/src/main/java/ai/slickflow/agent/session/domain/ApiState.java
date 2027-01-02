package ai.slickflow.agent.session.domain;

import ai.slickflow.agent.session.domain.AgentState.Event;
import ai.slickflow.agent.session.domain.AgentState.Session;
import ai.slickflow.agent.session.domain.ApiFailure.Code;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class ApiState {
    private ApiState() { }
    public enum Kind { USER, SERVICE, WORKER }
    public enum Permission {
        SESSION_READ("agent.sessions.read"), SESSION_WRITE("agent.sessions.write"), PROFILE_READ("agent.models.read");
        private final String scope;
        Permission(String scope) { this.scope = scope; }
        public String scope() { return scope; }
    }
    public record Caller(String issuer, String subject, Set<String> scopes) {
        public Caller {
            text(issuer, 1024); text(subject, 1024);
            if (scopes == null || scopes.size() > 128) throw invalid();
            scopes = Set.copyOf(scopes);
            scopes.forEach(scope -> text(scope, 128));
        }
        @Override public String toString() { return "Caller[redacted]"; }
    }
    public record Grant(String subject, Kind kind, Set<Permission> permissions, Map<UUID, Set<UUID>> projects) {
        public Grant {
            text(subject, 1024);
            if (kind == null || permissions == null || projects == null || projects.size() > 64) throw invalid();
            permissions = Set.copyOf(permissions);
            var copy = new LinkedHashMap<UUID, Set<UUID>>();
            projects.forEach((project, profiles) -> {
                if (project == null || profiles == null || profiles.size() > 64) throw invalid();
                copy.put(project, Set.copyOf(profiles));
            });
            projects = Map.copyOf(copy);
        }
        @Override public String toString() { return "Grant[redacted]"; }
    }
    public record Created(UUID id, long version) { }
    public record Submitted(UUID runId, UUID sessionId, long inputEventSequence, long version) { }
    public record SessionView(Session session, UUID currentRunId) { }
    public record HistoryPage(List<Event> events, long nextAfter, boolean hasMore) {
        public HistoryPage { events = List.copyOf(events); }
        @Override public String toString() { return "HistoryPage[redacted]"; }
    }
    public record PublicProfile(UUID id, String key, long revision, boolean toolCalling, boolean jsonObject) { }

    static void text(String value, int maximum) {
        if (value == null || value.isBlank() || value.length() > maximum
                || value.chars().anyMatch(Character::isISOControl)) throw invalid();
    }
    private static ApiFailure invalid() { return new ApiFailure(Code.INVALID_REQUEST); }
}
