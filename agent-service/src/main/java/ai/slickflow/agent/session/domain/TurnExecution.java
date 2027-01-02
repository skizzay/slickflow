package ai.slickflow.agent.session.domain;

import ai.slickflow.agent.session.domain.AgentState.Run;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.experimental.Accessors;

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
        private static final long PREPARATION_ALLOWANCE_MILLIS = 4000;
        private static final long SETTLEMENT_ALLOWANCE_MILLIS = 1000;

        public Intent { messages = List.copyOf(messages); }

        public long maximumCallWindowMillis() {
            return profile.timeoutMillis() + PREPARATION_ALLOWANCE_MILLIS;
        }

        public long requiredLeaseMillis() {
            return maximumCallWindowMillis() + SETTLEMENT_ALLOWANCE_MILLIS;
        }
        @Override public String toString() { return "Intent[redacted]"; }
    }
    public record Output(String content, long promptTokens, long completionTokens, boolean hasToolCalls) {
        @Override public String toString() { return "Output[redacted]"; }
    }
    @Getter
    @Accessors(fluent = true)
    @RequiredArgsConstructor
    public enum Failure {
        MODEL_UNAVAILABLE(false),
        WORKSPACE_UNVERIFIED(false),
        EMPTY_INPUT(false),
        INPUT_BUDGET(false),
        CLAIM_BUDGET(false),
        WALL_TIME_BUDGET(false),
        TOKEN_BUDGET(false),
        INVALID_OUTPUT(false),
        INFERENCE_UNCERTAIN(true),
        LEASE_EXPIRED(true),
        LEASE_EXPIRED_BEFORE_INFERENCE(false);

        private final boolean requiresReconciliation;
    }
    public static final class Rejected extends RuntimeException {
        @Getter @Accessors(fluent = true)
        private final Failure reason;
        public Rejected(Failure reason) {
            super("Inference rejected");
            this.reason = reason;
        }
    }
}
