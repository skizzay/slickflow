package ai.slickflow.agent.session.domain;

import java.util.Map;
import java.util.UUID;

/** Storage values; these are not remote authorization or inference contracts. */
public final class AgentState {
    private AgentState() {}

    public enum RunStatus {
        QUEUED, RUNNING, PAUSING, PAUSED, WAITING_APPROVAL, RECONCILING, CANCELLING,
        SUCCEEDED, FAILED, CANCELLED;

        public boolean terminal() {
            return this == SUCCEEDED || this == FAILED || this == CANCELLED;
        }
    }

    public record Session(UUID id, UUID projectId, String ownerIssuer, String ownerSubject,
                          String title, String status, long version, long nextEventSequence) {
        public Session {
            required(id); required(projectId); text(ownerIssuer); text(ownerSubject); text(title); maximum(title, 512);
            if (!"OPEN".equals(status) && !"ARCHIVED".equals(status)) throw invalid();
            if (version < 0 || nextEventSequence < 1) throw invalid();
        }
    }

    public record Profile(UUID id, String key, long revision, Map<String, String> configuration, String digest) {
        public Profile {
            required(id); text(key); maximum(key, 128); if (revision < 1) throw invalid();
            configuration = payload(configuration); AgentState.digest(digest);
        }
    }

    public record Run(UUID id, UUID sessionId, UUID profileRevisionId, long inputEventSequence,
                      long checkpointSequence, RunStatus status, String nextAction, long version) {}

    public record Event(long sequence, UUID runId, String type, Map<String, String> payload) {
        public Event { payload = AgentState.payload(payload); }
    }

    public record Submission(UUID runId, long inputEventSequence, boolean replayed) {}

    public record StartRun(UUID sessionId, UUID runId, UUID profileRevisionId, UUID projectId,
                           String callerIssuer, String callerSubject, UUID idempotencyKey,
                           String requestDigest, Map<String, String> input) {
        public StartRun {
            required(sessionId); required(runId); required(profileRevisionId); required(projectId);
            text(callerIssuer); text(callerSubject); required(idempotencyKey); digest(requestDigest);
            input = payload(input);
        }
        @Override public String toString() { return "StartRun[redacted]"; }
    }

    public record Checkpoint(UUID sessionId, UUID runId, long expectedVersion, RunStatus status,
                             String nextAction, String eventType, Map<String, String> payload) {
        public Checkpoint {
            required(sessionId); required(runId); required(status);
            if (expectedVersion < 0) throw invalid();
            text(nextAction); text(eventType); maximum(nextAction, 128); maximum(eventType, 128); payload = AgentState.payload(payload);
        }
        @Override public String toString() { return "Checkpoint[redacted]"; }
    }

    public static final class Conflict extends RuntimeException {
        public Conflict() { this(null); }
        public Conflict(Throwable cause) { super("Agent state conflicts with the command", cause); }
    }
    public static final class Unavailable extends RuntimeException {
        public Unavailable() { this(null); }
        public Unavailable(Throwable cause) { super("Agent storage is unavailable", cause); }
    }

    private static void required(Object value) { if (value == null) throw invalid(); }
    private static void text(String value) {
        if (value == null || value.isBlank() || value.length() > 1024) throw invalid();
    }
    private static void maximum(String value, int length) { if (value.length() > length) throw invalid(); }
    private static void digest(String value) {
        if (value == null || !value.matches("[a-f0-9]{64}")) throw invalid();
    }
    private static Map<String, String> payload(Map<String, String> value) {
        required(value);
        var copy = Map.copyOf(value);
        if (copy.size() > 128 || copy.entrySet().stream()
                .anyMatch(e -> e.getKey().length() > 256 || e.getValue().length() > 16384)
                || copy.entrySet().stream().mapToLong(e -> e.getKey().length() + e.getValue().length()).sum() > 32768)
            throw invalid();
        return copy;
    }
    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid agent storage value");
    }
}
