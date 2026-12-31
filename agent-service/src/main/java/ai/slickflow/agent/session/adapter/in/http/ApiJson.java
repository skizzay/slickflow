package ai.slickflow.agent.session.adapter.in.http;

import ai.slickflow.agent.session.domain.ApiFailure;
import ai.slickflow.agent.session.domain.ApiFailure.Code;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public final class ApiJson {
    private final JsonMapper json;
    private final int maximumBytes;
    public ApiJson(int maximumBytes) {
        this.maximumBytes = maximumBytes;
        var factory = JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(16)
                        .maxStringLength(65536).maxNumberLength(32).build()).build();
        json = JsonMapper.builder(factory).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    }
    public record Create(UUID projectId, String title) { }
    public record Submit(UUID profileId, Map<String, String> input) { }
    public Create create(byte[] body) {
        var root = object(body, Set.of("projectId", "title"));
        return new Create(uuid(text(root.get("projectId"))), text(root.get("title")));
    }
    public Submit submit(byte[] body) {
        var root = object(body, Set.of("profileId", "input"));
        var node = root.get("input");
        if (!node.isObject() || node.size() > 128) throw invalid();
        var input = new LinkedHashMap<String, String>();
        for (var entry : node.properties()) input.put(entry.getKey(), text(entry.getValue()));
        return new Submit(uuid(text(root.get("profileId"))), Map.copyOf(input));
    }
    public UUID control(byte[] body) {
        var root = root(body);
        if (root.isEmpty()) return null;
        if (root.size() != 1 || !root.has("profileId")) throw invalid();
        return uuid(text(root.get("profileId")));
    }
    private JsonNode object(byte[] body, Set<String> fields) {
        var root = root(body);
        if (root.size() != fields.size() || fields.stream().anyMatch(field -> !root.has(field))) throw invalid();
        return root;
    }
    private JsonNode root(byte[] body) {
        if (body == null || body.length == 0) throw invalid();
        if (body.length > maximumBytes) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
        try {
            var root = json.readTree(body);
            if (root == null || !root.isObject()) throw invalid();
            return root;
        } catch (RuntimeException failure) { throw invalid(); }
    }
    private String text(JsonNode node) { if (node == null || !node.isTextual()) throw invalid(); return node.stringValue(); }
    public static UUID uuid(String value) {
        try {
            var id = UUID.fromString(value);
            if (!id.toString().equalsIgnoreCase(value)) throw invalid();
            return id;
        } catch (RuntimeException failure) { throw invalid(); }
    }
    private static ApiFailure invalid() { return new ApiFailure(Code.INVALID_REQUEST); }
}
