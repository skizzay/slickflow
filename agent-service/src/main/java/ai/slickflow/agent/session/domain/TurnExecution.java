package ai.slickflow.agent.session.domain;

import ai.slickflow.agent.session.domain.AgentState.Run;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class TurnExecution {
    private TurnExecution() {}

    public record Claim(Run run, UUID owner, long fence, Instant deadline) {}
    public enum Role { SYSTEM, USER, ASSISTANT }
    public record Message(Role role, String content) {
        @Override public String toString() { return "Message[redacted]"; }
    }
    public record PriorTurn(String user, String assistant) {
        @Override public String toString() { return "PriorTurn[redacted]"; }
    }
    public record Context(String input, List<PriorTurn> recentNewestFirst) {
        @Override public String toString() { return "Context[redacted]"; }
    }
    public record Profile(UUID id, String fingerprint, int contextTokens, int maxOutputTokens, int timeoutMillis) {}
    public record Intent(UUID stepId, Profile profile, List<Message> messages, Instant deadline) {
        public Intent { messages = List.copyOf(messages); }
        @Override public String toString() { return "Intent[redacted]"; }
    }
    public record Output(String content, long promptTokens, long completionTokens, boolean hasToolCalls) {
        @Override public String toString() { return "Output[redacted]"; }
    }
    public enum Failure {
        MODEL_UNAVAILABLE, EMPTY_INPUT, INPUT_BUDGET, WALL_TIME_BUDGET, TOKEN_BUDGET, INVALID_OUTPUT, INFERENCE_UNCERTAIN
    }
    public static final class Rejected extends RuntimeException {
        private final Failure reason;
        public Rejected(Failure reason) {
            super("Inference rejected");
            this.reason = reason;
        }
        public Failure reason() { return reason; }
    }
}
