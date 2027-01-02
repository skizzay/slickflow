package ai.slickflow.agent.model.domain;

import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;

public final class InferenceState {
    private InferenceState() {}
    public enum Role { SYSTEM, USER, ASSISTANT }
    public enum ArgumentType { STRING, INTEGER, NUMBER, BOOLEAN }
    public record Message(Role role, String content) {
        public Message {
            require(role != null && content != null && !content.isBlank() && content.length() <= 65536);
        }
        @Override public String toString() { return "Message[redacted]"; }
    }
    public record ToolDefinition(String name, String description, Map<String, ArgumentType> properties, Set<String> required) {
        public ToolDefinition {
            InferenceState.name(name); require(description != null && description.length() <= 1024 && properties != null && required != null);
            properties = Map.copyOf(properties); required = Set.copyOf(required);
            require(properties.size() <= 32 && properties.keySet().containsAll(required));
            properties.keySet().forEach(InferenceState::name);
        }
    }
    public record Request(List<Message> messages, List<ToolDefinition> tools, boolean jsonObject,
                          OptionalLong deadlineNanos) {
        public Request(List<Message> messages, List<ToolDefinition> tools, boolean jsonObject) {
            this(messages, tools, jsonObject, OptionalLong.empty());
        }
        public Request {
            require(messages != null && !messages.isEmpty() && messages.size() <= 64 && tools != null && tools.size() <= 16);
            messages = List.copyOf(messages); tools = List.copyOf(tools);
            require(messages.stream().mapToLong(message -> message.content().length()).sum() <= 131072);
            require(tools.stream().map(ToolDefinition::name).distinct().count() == tools.size());
            require((!jsonObject || tools.isEmpty()) && deadlineNanos != null);
        }
        @Override public String toString() { return "InferenceRequest[redacted]"; }
    }
    public record ToolCall(String id, String name, Map<String, Object> arguments) {
        public ToolCall {
            require(id != null && !id.isBlank() && id.length() <= 128); InferenceState.name(name);
            require(arguments != null && arguments.size() <= 32);
            arguments = Map.copyOf(arguments);
        }
        @Override public String toString() { return "ToolCall[redacted]"; }
    }
    public record Usage(long promptTokens, long completionTokens) {
        public Usage { require(promptTokens >= 0 && completionTokens >= 0); }
    }
    public record Completion(String content, List<ToolCall> toolCalls, Usage usage) {
        public Completion {
            require(content != null && content.length() <= 262144 && toolCalls != null && toolCalls.size() <= 16 && usage != null);
            toolCalls = List.copyOf(toolCalls);
            require(!content.isBlank() || !toolCalls.isEmpty());
        }
        @Override public String toString() { return "Completion[redacted]"; }
    }
    public record QualificationReport(UUID profileId, String fingerprint, String endpointFingerprint,
                                      boolean conversation, boolean tools, boolean jsonObject) {}

    private static void name(String value) {
        require(value != null && value.matches("[A-Za-z_][A-Za-z0-9_]{0,63}"));
    }
    private static void require(boolean condition) {
        if (!condition) throw new ModelFailure(ModelFailure.Code.INVALID_REQUEST);
    }
}
