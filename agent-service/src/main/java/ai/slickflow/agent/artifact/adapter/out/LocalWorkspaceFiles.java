package ai.slickflow.agent.artifact.adapter.out;

import ai.slickflow.agent.artifact.application.port.out.WorkspaceFiles;
import ai.slickflow.agent.artifact.domain.ArtifactState.Code;
import ai.slickflow.agent.artifact.domain.ArtifactState.Failure;
import ai.slickflow.agent.artifact.domain.ArtifactState.Pin;
import ai.slickflow.agent.artifact.domain.ArtifactState.Snapshot;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import lombok.RequiredArgsConstructor;

import static ai.slickflow.agent.artifact.domain.ArtifactState.SNAPSHOT_MARKER;
import static ai.slickflow.agent.artifact.domain.ArtifactState.failure;

/** Service-private recovered files, reserved for explicit provisioning into an isolated executor. */
@RequiredArgsConstructor
public final class LocalWorkspaceFiles implements WorkspaceFiles {
    private final Path root;

    @Override public void restore(Pin pin, Snapshot snapshot) {
        try {
            var target = target(pin, true);
            if (ManagedFiles.attributes(target).isEmpty()) write(target, pin, snapshot);
            verify(pin, snapshot);
        } catch (IOException io) {
            throw new Failure(Code.STORAGE_UNAVAILABLE, io);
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
        } catch (NoSuchFileException absent) {
            throw new Failure(Code.WORKSPACE_UNVERIFIED, absent);
        } catch (IOException io) {
            throw new Failure(Code.STORAGE_UNAVAILABLE, io);
        }
    }

    private Path target(Pin pin, boolean create) throws IOException {
        if (root == null || ManagedFiles.attributes(root).filter(BasicFileAttributes::isDirectory).isEmpty())
            throw failure(Code.STORAGE_UNAVAILABLE);
        var workspaces = directory(root.resolve("workspaces"), create);
        return directory(workspaces.resolve(pin.snapshot().projectId().toString()), create)
                .resolve(pin.runId().toString());
    }

    private static Path directory(Path path, boolean create) throws IOException {
        if (create) ManagedFiles.createDirectory(path);
        requireDirectory(path);
        return path;
    }

    private static void requireDirectory(Path path) throws IOException {
        if (ManagedFiles.attributes(path).filter(BasicFileAttributes::isDirectory).isEmpty())
            throw failure(Code.WORKSPACE_UNVERIFIED);
    }

    private static void requireBytes(Path path, byte[] expected) throws IOException {
        if (ManagedFiles.attributes(path).filter(BasicFileAttributes::isRegularFile).isEmpty()) throw failure(Code.WORKSPACE_UNVERIFIED);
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
