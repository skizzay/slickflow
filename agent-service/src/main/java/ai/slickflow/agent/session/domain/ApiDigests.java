package ai.slickflow.agent.session.domain;

import ai.slickflow.agent.session.domain.ApiFailure.Code;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/** Versioned, length-framed server digests; request bodies never supply replay digests. */
public final class ApiDigests {
    private ApiDigests() { }
    public static String create(UUID projectId, String title) {
        return hash(output -> { text(output, "agent-create-session-v1"); text(output, projectId.toString()); text(output, title); });
    }
    public static String submit(UUID sessionId, UUID profileId, Map<String, String> input, long expectedVersion) {
        return hash(output -> {
            text(output, "agent-submit-run-v1"); text(output, sessionId.toString()); text(output, profileId.toString());
            output.writeLong(expectedVersion); output.writeInt(input.size());
            for (var entry : new TreeMap<>(input).entrySet()) { text(output, entry.getKey()); text(output, entry.getValue()); }
        });
    }
    public static String control(RunControl.Request request) {
        return hash(output -> {
            text(output, "agent-control-run-v1"); text(output, request.runId().toString());
            text(output, request.action().name());
            text(output, request.profileId() == null ? "" : request.profileId().toString());
            output.writeLong(request.version());
        });
    }
    public static Map<String, String> input(Map<String, String> input) {
        try {
            var copy = Map.copyOf(input);
            if (copy.size() > 128 || copy.entrySet().stream().anyMatch(entry -> entry.getKey().length() > 256
                    || entry.getValue().length() > 16384 || entry.getKey().indexOf(0) >= 0 || entry.getValue().indexOf(0) >= 0)
                    || copy.entrySet().stream().mapToLong(entry -> entry.getKey().length() + entry.getValue().length()).sum() > 32768)
                throw new ApiFailure(Code.INVALID_REQUEST);
            return copy;
        } catch (NullPointerException failure) { throw new ApiFailure(Code.INVALID_REQUEST); }
    }
    private static void text(DataOutputStream output, String value) throws IOException {
        try {
            var encoded = StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(value));
            byte[] bytes = new byte[encoded.remaining()];
            encoded.get(bytes);
            output.writeInt(bytes.length); output.write(bytes);
        } catch (CharacterCodingException failure) { throw new ApiFailure(Code.INVALID_REQUEST); }
    }
    private static String hash(Encoder encoder) {
        try {
            var bytes = new ByteArrayOutputStream();
            try (var output = new DataOutputStream(bytes)) { encoder.write(output); }
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray()));
        } catch (IOException | NoSuchAlgorithmException failure) {
            throw new IllegalStateException("Agent command digest is unavailable");
        }
    }
    private interface Encoder { void write(DataOutputStream output) throws IOException; }
}
