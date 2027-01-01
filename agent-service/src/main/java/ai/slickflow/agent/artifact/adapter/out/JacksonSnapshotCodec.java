package ai.slickflow.agent.artifact.adapter.out;

import ai.slickflow.agent.artifact.application.port.out.SnapshotCodec;
import ai.slickflow.agent.artifact.domain.ArtifactState.Code;
import ai.slickflow.agent.artifact.domain.ArtifactState.Failure;
import ai.slickflow.agent.artifact.domain.ArtifactState.Snapshot;
import ai.slickflow.agent.artifact.domain.ArtifactState.Workspace;
import java.util.Map;
import java.util.TreeMap;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

public final class JacksonSnapshotCodec implements SnapshotCodec {
    private final JsonMapper json = JsonMapper.builder(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();

    @Override public byte[] encode(Snapshot snapshot) {
        return json.writeValueAsBytes(new Manifest(1, snapshot.workspace(), new TreeMap<>(snapshot.files())));
    }

    @Override public Snapshot decode(byte[] bytes) {
        try {
            var manifest = json.readValue(bytes, Manifest.class);
            if (manifest == null || manifest.version() != 1) throw new IllegalArgumentException("Unsupported snapshot format");
            return new Snapshot(manifest.workspace(), manifest.files());
        } catch (RuntimeException invalid) {
            throw new Failure(Code.INVALID, invalid);
        }
    }

    private record Manifest(int version, Workspace workspace, Map<String, String> files) {}
}
