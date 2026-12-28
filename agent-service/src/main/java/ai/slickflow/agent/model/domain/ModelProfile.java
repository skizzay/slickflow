package ai.slickflow.agent.model.domain;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.UUID;

/** Immutable nonsecret administrator configuration, independent of any workflow product. */
public record ModelProfile(UUID id, String key, long revision, String endpointAlias, Identity identity,
                           Limits limits, Generation generation, Capabilities capabilities, String secretReference) {
    public ModelProfile {
        require(id != null && revision > 0 && identity != null && limits != null && generation != null && capabilities != null);
        alias(key); alias(endpointAlias);
        require(secretReference != null && (secretReference.isEmpty()
                || secretReference.matches("SLICKFLOW_AGENT_INFERENCE_[A-Z0-9_]{1,64}")));
    }

    public record Identity(String servedModel, String ggufSha256, String quantization, List<String> adapterSha256,
                           String llamaBuild, String chatTemplateSha256, String toolAdapterVersion) {
        public Identity {
            text(servedModel, 128); digest(ggufSha256); text(quantization, 64); text(llamaBuild, 128);
            digest(chatTemplateSha256);
            require(adapterSha256 != null && adapterSha256.size() <= 8);
            adapterSha256 = List.copyOf(adapterSha256);
            adapterSha256.forEach(ModelProfile::digest);
            require("openai-chat-v1".equals(toolAdapterVersion));
        }
    }
    public record Limits(int contextTokens, int maxOutputTokens, int maxRequestBytes, int maxResponseBytes,
                         int concurrency, int timeoutMillis) {
        public Limits {
            require(contextTokens >= 256 && contextTokens <= 262144 && maxOutputTokens > 0 && maxOutputTokens < contextTokens);
            require(maxRequestBytes >= 1024 && maxRequestBytes <= 262144 && maxResponseBytes >= 1024 && maxResponseBytes <= 1048576);
            require(concurrency >= 1 && concurrency <= 16 && timeoutMillis >= 100 && timeoutMillis <= 120000);
        }
    }
    public record Generation(double temperature, double topP, long seed, List<String> stop) {
        public Generation {
            require(Double.isFinite(temperature) && temperature >= 0 && temperature <= 2
                    && Double.isFinite(topP) && topP > 0 && topP <= 1 && seed >= 0);
            require(stop != null && stop.size() <= 16);
            stop = List.copyOf(stop);
            stop.forEach(value -> text(value, 256));
        }
    }
    public record Capabilities(boolean toolCalling, boolean jsonObject) {}

    /** Versioned, length-framed encoding prevents ambiguous field concatenation. */
    public String fingerprint() {
        try {
            var bytes = new ByteArrayOutputStream();
            try (var output = new DataOutputStream(bytes)) {
                output.writeUTF("agent-model-profile-v1");
                output.writeLong(id.getMostSignificantBits()); output.writeLong(id.getLeastSignificantBits());
                output.writeUTF(key); output.writeLong(revision); output.writeUTF(endpointAlias);
                output.writeUTF(identity.servedModel()); output.writeUTF(identity.ggufSha256()); output.writeUTF(identity.quantization());
                output.writeInt(identity.adapterSha256().size());
                for (String value : identity.adapterSha256()) output.writeUTF(value);
                output.writeUTF(identity.llamaBuild()); output.writeUTF(identity.chatTemplateSha256());
                output.writeUTF(identity.toolAdapterVersion());
                output.writeInt(limits.contextTokens()); output.writeInt(limits.maxOutputTokens());
                output.writeInt(limits.maxRequestBytes()); output.writeInt(limits.maxResponseBytes());
                output.writeInt(limits.concurrency()); output.writeInt(limits.timeoutMillis());
                output.writeDouble(generation.temperature()); output.writeDouble(generation.topP()); output.writeLong(generation.seed());
                output.writeInt(generation.stop().size());
                for (String value : generation.stop()) output.writeUTF(value);
                output.writeBoolean(capabilities.toolCalling()); output.writeBoolean(capabilities.jsonObject());
                output.writeUTF(secretReference);
            }
            return ModelDigests.sha256(bytes.toByteArray());
        } catch (IOException impossible) { throw new IllegalStateException("Model fingerprint unavailable"); }
    }

    static void alias(String value) { require(value != null && value.matches("[a-z][a-z0-9_-]{0,63}")); }
    static void digest(String value) { require(value != null && value.matches("[a-f0-9]{64}")); }
    static void text(String value, int limit) {
        require(value != null && !value.isBlank() && value.length() <= limit
                && value.chars().noneMatch(character -> Character.isISOControl(character)));
    }
    static void require(boolean condition) {
        if (!condition) throw new IllegalArgumentException("Invalid model configuration");
    }
}
