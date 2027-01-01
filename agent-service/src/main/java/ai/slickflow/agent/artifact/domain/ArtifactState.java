package ai.slickflow.agent.artifact.domain;

import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import lombok.Getter;
import lombok.experimental.Accessors;

public final class ArtifactState {
    public static final int MAX_BYTES = 1_048_576;
    public static final String SNAPSHOT_MARKER = ".slickflow-snapshot";

    private ArtifactState() {}

    public record Key(UUID projectId, UUID id) {
        public Key { Objects.requireNonNull(projectId); Objects.requireNonNull(id); }
    }

    public record Metadata(Key key, String sha256, long size) {
        public Metadata {
            Objects.requireNonNull(key);
            if (sha256 == null || !sha256.matches("[a-f0-9]{64}") || size < 0) throw failure(Code.INVALID);
        }
    }

    public record Workspace(String repository, String commit, String branch, long generation) {
        public Workspace {
            if (!label(repository) || !label(branch) || commit == null
                    || !commit.matches("[a-f0-9]{40}([a-f0-9]{24})?") || generation < 1) throw failure(Code.INVALID);
        }
        private static boolean label(String value) {
            return value != null && !value.isBlank() && value.length() <= 512
                    && value.chars().noneMatch(Character::isISOControl);
        }
    }

    public record Sweep(UUID nextAfter, int examined, int removed) {}

    public record Pin(UUID runId, Workspace workspace, Key snapshot) {
        public Pin { Objects.requireNonNull(runId); Objects.requireNonNull(workspace); Objects.requireNonNull(snapshot); }
    }

    /** The exact restoration bundle. Paths name files inside an isolated checkout. */
    public record Snapshot(Workspace workspace, Map<String, String> files) {
        public Snapshot {
            Objects.requireNonNull(workspace);
            files = Map.copyOf(files);
            if (files.isEmpty() || files.size() > 128
                    || files.values().stream().mapToLong(String::length).sum() > MAX_BYTES || files.keySet().stream().anyMatch(path ->
                    path.length() > 512 || !path.matches("[A-Za-z0-9._-]+(/[A-Za-z0-9._-]+)*")
                    || Arrays.stream(path.split("/")).anyMatch(segment ->
                        segment.equals(".") || segment.equals("..") || segment.equalsIgnoreCase(".git")
                        || segment.equalsIgnoreCase(SNAPSHOT_MARKER))))
                throw failure(Code.INVALID);
            files.values().forEach(Snapshot::validateBytes);
            for (String path : files.keySet()) {
                if (files.keySet().stream().anyMatch(other -> other.startsWith(path + "/"))) throw failure(Code.INVALID);
            }
        }
        private static void validateBytes(String encoded) {
            try {
                if (!Base64.getEncoder().encodeToString(Base64.getDecoder().decode(encoded)).equals(encoded))
                    throw failure(Code.INVALID);
            } catch (IllegalArgumentException invalid) {
                throw new Failure(Code.INVALID, invalid);
            }
        }
        @Override public String toString() { return "Snapshot[redacted]"; }
    }

    public enum Code { INVALID, NOT_FOUND, CONFLICT, DIGEST_MISMATCH, STORAGE_UNAVAILABLE, WORKSPACE_UNVERIFIED }

    public static Failure failure(Code code) { return new Failure(code, null); }

    @Getter
    @Accessors(fluent = true)
    public static final class Failure extends RuntimeException {
        private final Code code;
        public Failure(Code code, Throwable cause) {
            super("Agent artifact operation failed: " + code.name(), cause);
            this.code = code;
        }
    }
}
