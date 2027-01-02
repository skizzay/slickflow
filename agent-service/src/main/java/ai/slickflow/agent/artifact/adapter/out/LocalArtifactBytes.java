package ai.slickflow.agent.artifact.adapter.out;

import ai.slickflow.agent.artifact.domain.ArtifactState;
import ai.slickflow.agent.artifact.application.port.out.ArtifactBytes;
import ai.slickflow.agent.artifact.domain.ArtifactState.Code;
import ai.slickflow.agent.artifact.domain.ArtifactState.Failure;
import ai.slickflow.agent.artifact.domain.ArtifactState.Key;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.Optional;
import java.util.TreeSet;
import java.util.UUID;

/** Managed, service-private storage. All mutations occur under the catalog's per-key lock. */
public final class LocalArtifactBytes implements ArtifactBytes {
    private final Path root;

    public LocalArtifactBytes(Path root) { this.root = root == null ? null : root.toAbsolutePath().normalize(); }

    @Override public Optional<byte[]> read(Key key) {
        try {
            var file = folder(key, false).resolve(key.id().toString());
            var attributes = ManagedFiles.attributes(file).orElseThrow(() -> new NoSuchFileException(file.toString()));
            if (!attributes.isRegularFile()) throw unavailable(null);
            try (var stream = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                var bytes = stream.readNBytes(ArtifactState.MAX_BYTES + 1);
                if (bytes.length > ArtifactState.MAX_BYTES) throw new Failure(Code.DIGEST_MISMATCH, null);
                return Optional.of(bytes);
            }
        } catch (NoSuchFileException absent) {
            return Optional.empty();
        } catch (IOException failure) {
            throw unavailable(failure);
        }
    }

    @Override public void promote(Key key, byte[] bytes) {
        try {
            var directory = folder(key, true);
            var stage = directory.resolve(key.id() + ".part");
            Files.deleteIfExists(stage);
            try (var channel = FileChannel.open(stage, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                var buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            Files.move(stage, directory.resolve(key.id().toString()), StandardCopyOption.ATOMIC_MOVE);
            forceDirectory(directory);
        } catch (IOException failure) {
            throw unavailable(failure);
        }
    }

    @Override public boolean reap(Key key) {
        try {
            var directory = folder(key, false);
            boolean deleted = Files.deleteIfExists(directory.resolve(key.id().toString()));
            if (Files.deleteIfExists(directory.resolve(key.id() + ".part")) || deleted) {
                forceDirectory(directory);
                return true;
            }
            return false;
        } catch (NoSuchFileException absent) {
            return false;
        } catch (IOException failure) {
            throw unavailable(failure);
        }
    }

    @Override public List<Key> candidates(UUID project, UUID after, int limit) {
        var next = new TreeSet<UUID>();
        try (var files = Files.newDirectoryStream(folder(project, false))) {
            for (var file : files) {
                artifactId(file.getFileName().toString()).filter(id -> after == null || id.compareTo(after) > 0)
                        .ifPresent(id -> {
                            next.add(id);
                            if (next.size() > limit) next.pollLast();
                        });
            }
        } catch (NoSuchFileException absent) {
            return List.of();
        } catch (DirectoryIteratorException failure) {
            throw unavailable(failure.getCause());
        } catch (IOException failure) {
            throw unavailable(failure);
        }
        return next.stream().map(id -> new Key(project, id)).toList();
    }

    private static Optional<UUID> artifactId(String name) {
        String value = name.endsWith(".part") ? name.substring(0, name.length() - 5) : name;
        try {
            var id = UUID.fromString(value);
            return id.toString().equals(value) ? Optional.of(id) : Optional.empty();
        } catch (IllegalArgumentException invalid) {
            return Optional.empty();
        }
    }

    private Path folder(Key key, boolean create) throws IOException { return folder(key.projectId(), create); }

    private Path folder(UUID project, boolean create) throws IOException {
        if (root == null || ManagedFiles.attributes(root).filter(BasicFileAttributes::isDirectory).isEmpty())
            throw unavailable(null);
        var directory = root.resolve(project.toString());
        if (create && ManagedFiles.createDirectory(directory)) forceDirectory(root);
        var attributes = ManagedFiles.attributes(directory).orElseThrow(() -> new NoSuchFileException(project.toString()));
        if (!attributes.isDirectory()) throw unavailable(null);
        return directory;
    }

    private static void forceDirectory(Path directory) throws IOException {
        try (var channel = FileChannel.open(directory, StandardOpenOption.READ)) {
            channel.force(true);
        }
    }

    private static Failure unavailable(Throwable cause) { return new Failure(Code.STORAGE_UNAVAILABLE, cause); }
}
