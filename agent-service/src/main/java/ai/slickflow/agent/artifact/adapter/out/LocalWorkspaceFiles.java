package ai.slickflow.agent.artifact.adapter.out;

import ai.slickflow.agent.artifact.application.port.out.WorkspaceFiles;
import ai.slickflow.agent.artifact.domain.ArtifactState.Code;
import ai.slickflow.agent.artifact.domain.ArtifactState.Failure;
import ai.slickflow.agent.artifact.domain.ArtifactState.Pin;
import ai.slickflow.agent.artifact.domain.ArtifactState.Snapshot;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;

import static ai.slickflow.agent.artifact.domain.ArtifactState.SNAPSHOT_MARKER;
import static ai.slickflow.agent.artifact.domain.ArtifactState.failure;

/** Service-private recovered files, reserved for explicit provisioning into an isolated executor. */
public final class LocalWorkspaceFiles implements WorkspaceFiles {
    private final Path root;

    public LocalWorkspaceFiles(Path root) { this.root = root; }

    @Override public void restore(Pin pin, Snapshot snapshot) {
        try {
            var target = target(pin, true);
            if (Files.notExists(target, LinkOption.NOFOLLOW_LINKS)) write(target, pin, snapshot);
            verify(pin, snapshot);
        } catch (IOException io) {
            throw new Failure(Code.WORKSPACE_UNVERIFIED, io);
        }
    }

    @Override public void verify(Pin pin, Snapshot snapshot) {
        try {
            var target = target(pin, false);
            requireDirectory(target);
            requireBytes(target.resolve(SNAPSHOT_MARKER), marker(pin));
            for (var file : snapshot.files().entrySet()) {
                var path = target.resolve(file.getKey());
                for (var parent = path.getParent(); !parent.equals(target); parent = parent.getParent())
                    requireDirectory(parent);
                requireBytes(path, Base64.getDecoder().decode(file.getValue()));
            }
        } catch (IOException io) {
            throw new Failure(Code.WORKSPACE_UNVERIFIED, io);
        }
    }

    private Path target(Pin pin, boolean create) throws IOException {
        requireDirectory(root);
        var workspaces = directory(root.resolve("workspaces"), create);
        return directory(workspaces.resolve(pin.snapshot().projectId().toString()), create)
                .resolve(pin.runId().toString());
    }

    private static Path directory(Path path, boolean create) throws IOException {
        if (create && Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) {
            try { Files.createDirectory(path); }
            catch (FileAlreadyExistsException concurrentCreation) { /* Validate below. */ }
        }
        requireDirectory(path);
        return path;
    }

    private static void requireDirectory(Path path) {
        if (path == null || !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
            throw failure(Code.WORKSPACE_UNVERIFIED);
    }

    private static void requireBytes(Path path, byte[] expected) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw failure(Code.WORKSPACE_UNVERIFIED);
        try (var stream = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            if (!Arrays.equals(expected, stream.readNBytes(expected.length + 1))) throw failure(Code.WORKSPACE_UNVERIFIED);
        }
    }

    private static void write(Path target, Pin pin, Snapshot snapshot) throws IOException {
        var stage = Files.createTempDirectory(target.getParent(), ".restore-");
        try {
            for (var file : snapshot.files().entrySet()) {
                var path = stage.resolve(file.getKey());
                Files.createDirectories(path.getParent());
                Files.write(path, Base64.getDecoder().decode(file.getValue()));
            }
            Files.write(stage.resolve(SNAPSHOT_MARKER), marker(pin));
            Files.move(stage, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException failure) {
            try (var paths = Files.walk(stage)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private static byte[] marker(Pin pin) {
        return pin.snapshot().id().toString().getBytes(StandardCharsets.US_ASCII);
    }
}
