package ai.slickflow.agent.session.domain;

import ai.slickflow.agent.session.domain.AgentState.Conflict;
import ai.slickflow.agent.session.domain.AgentState.RunStatus;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

public final class RunControl {
    private RunControl() {}

    public enum Action { PAUSE, RESUME, CANCEL }
    public record Request(UUID runId, Action action, UUID profileId, UUID key, long version) {
        public Request {
            Objects.requireNonNull(runId);
            Objects.requireNonNull(action);
            Objects.requireNonNull(key);
            if (version < 0 || profileId != null && action != Action.RESUME) throw new IllegalArgumentException();
        }
    }
    public record Command(Request request, UUID sessionId, UUID projectId, String issuer, String subject,
                          String digest) {}
    public record Accepted(UUID runId, RunStatus status, long version) {}
    public record Transition(RunStatus status, String next, String event) {
        public Map<String, String> audit(Command command, UUID priorProfile) {
            var requested = command.request().profileId();
            if (requested == null || requested.equals(priorProfile)) return Map.of("actor", command.subject());
            return Map.of("actor", command.subject(), "previousProfileId", priorProfile.toString(),
                    "profileId", requested.toString());
        }
    }

    public static Transition decide(Action action, RunStatus current) {
        return switch (action) {
            case PAUSE -> switch (current) {
                case QUEUED -> paused();
                case RUNNING -> new Transition(RunStatus.PAUSING, "SETTLE_PAUSE", "RUN_PAUSE_REQUESTED");
                default -> throw new Conflict();
            };
            case RESUME -> {
                if (current != RunStatus.PAUSED) throw new Conflict();
                yield new Transition(RunStatus.QUEUED, "PREPARE_CONTEXT", "RUN_RESUMED");
            }
            case CANCEL -> switch (current) {
                case QUEUED, PAUSED -> cancelled();
                case RUNNING, PAUSING -> new Transition(RunStatus.CANCELLING, "SETTLE_CANCEL", "RUN_CANCEL_REQUESTED");
                case RECONCILING -> new Transition(RunStatus.RECONCILING, "RECONCILE_CANCEL", "RUN_CANCEL_REQUESTED");
                default -> throw new Conflict();
            };
        };
    }

    public static Transition paused() { return new Transition(RunStatus.PAUSED, "AWAIT_RESUME", "RUN_PAUSED"); }
    public static Transition cancelled() { return new Transition(RunStatus.CANCELLED, "NONE", "RUN_CANCELLED"); }
}
