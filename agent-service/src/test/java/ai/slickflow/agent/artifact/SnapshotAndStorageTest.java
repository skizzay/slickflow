package ai.slickflow.agent.artifact;

import ai.slickflow.agent.artifact.adapter.out.JacksonSnapshotCodec;
import ai.slickflow.agent.artifact.adapter.out.LocalArtifactBytes;
import ai.slickflow.agent.artifact.adapter.out.LocalWorkspaceFiles;
import ai.slickflow.agent.artifact.domain.ArtifactState;
import ai.slickflow.agent.artifact.domain.ArtifactState.Code;
import ai.slickflow.agent.artifact.domain.ArtifactState.Failure;
import ai.slickflow.agent.artifact.domain.ArtifactState.Key;
import ai.slickflow.agent.artifact.domain.ArtifactState.Pin;
import ai.slickflow.agent.artifact.domain.ArtifactState.Snapshot;
import ai.slickflow.agent.artifact.domain.ArtifactState.Workspace;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

class SnapshotAndStorageTest {
    @ParameterizedTest
    @ValueSource(strings = {"../outside", "/root", "safe/../x", "safe/.GiT/config", "windows\\escape", "name//dup"})
    void invalidSnapshotPathsCannotEnterTheManifest(String path) {
        // Arrange
        var proposed = Map.of(path, "AA==");

        // Act
        var failure = catchThrowable(() -> new Snapshot(workspace(), proposed));

        // Assert
        assertFailure(failure, Code.INVALID);
    }

    @Test
    void snapshotRejectsFileDirectoryCollisionsInvalidBytesAndMalformedWireFormat() {
        // Arrange
        var codec = new JacksonSnapshotCodec();

        // Act
        var overlaps = catchThrowable(() -> new Snapshot(workspace(), Map.of("src", "", "src/file", "")));
        var badBase64 = catchThrowable(() -> new Snapshot(workspace(), Map.of("src", "*")));
        var nonCanonical = catchThrowable(() -> new Snapshot(workspace(), Map.of("src", "YQ")));
        var corrupt = catchThrowable(() -> codec.decode("{\"version\":2}".getBytes(StandardCharsets.UTF_8)));

        // Assert
        for (Throwable failure : new Throwable[]{overlaps, badBase64, nonCanonical, corrupt})
            assertFailure(failure, Code.INVALID);
        assertThat(badBase64).hasCauseInstanceOf(IllegalArgumentException.class);
        assertThat(corrupt).hasCauseInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void filesystemIgnoresAbsentCandidatesAndDoesNotFollowProjectOrFileSymlinks(@TempDir Path root) throws Exception {
        // Arrange
        var managed = Files.createDirectory(root.resolve("managed"));
        var outside = Files.createDirectory(root.resolve("outside"));
        var sentinel = Files.writeString(outside.resolve("fixture"), "keep");
        var bytes = new LocalArtifactBytes(managed);
        var empty = new Key(UUID.randomUUID(), UUID.randomUUID());
        var unsafeProject = new Key(UUID.randomUUID(), UUID.randomUUID());
        Files.createSymbolicLink(managed.resolve(unsafeProject.projectId().toString()), outside);
        var oversized = new Key(UUID.randomUUID(), UUID.randomUUID());
        var folder = Files.createDirectory(managed.resolve(oversized.projectId().toString()));
        Files.write(folder.resolve(oversized.id().toString()), new byte[ArtifactState.MAX_BYTES + 1]);
        var unsafeFile = new Key(oversized.projectId(), UUID.randomUUID());
        Files.createSymbolicLink(folder.resolve(unsafeFile.id().toString()), sentinel);

        // Act
        var missing = bytes.read(empty);
        var nothingToReap = bytes.reap(empty);
        var noCandidates = bytes.candidates(empty.projectId(), null, 5);
        var projectFailure = catchThrowable(() -> bytes.promote(unsafeProject, new byte[0]));
        var fileFailure = catchThrowable(() -> bytes.read(unsafeFile));
        var sizeFailure = catchThrowable(() -> bytes.read(oversized));

        // Assert
        assertThat(missing).isEmpty();
        assertThat(nothingToReap).isFalse();
        assertThat(noCandidates).isEmpty();
        assertFailure(projectFailure, Code.STORAGE_UNAVAILABLE);
        assertFailure(fileFailure, Code.STORAGE_UNAVAILABLE);
        assertFailure(sizeFailure, Code.DIGEST_MISMATCH);
        assertThat(Files.readString(sentinel)).isEqualTo("keep");
    }

    @Test
    void restoredCheckoutRejectsSymlinkSubstitutionAndSnapshotMarkerChanges(@TempDir Path root) throws Exception {
        // Arrange
        var project = UUID.randomUUID();
        var pin = new Pin(UUID.randomUUID(), workspace(), new Key(project, UUID.randomUUID()));
        var checkout = root.resolve("workspaces").resolve(project.toString()).resolve(pin.runId().toString());
        var recovered = new LocalWorkspaceFiles(root);
        var snapshot = new Snapshot(workspace(), Map.of("src/f", "AA=="));

        // Act
        var missing = catchThrowable(() -> recovered.verify(pin, snapshot));
        recovered.restore(pin, snapshot);
        var marker = checkout.resolve(ArtifactState.SNAPSHOT_MARKER);
        Files.writeString(marker, "another snapshot");
        var changed = catchThrowable(() -> recovered.verify(pin, snapshot));
        Files.writeString(marker, pin.snapshot().id().toString());
        var outside = Files.createDirectory(root.resolve("outside"));
        var original = checkout.resolve("src");
        Files.move(original, outside.resolve("src"));
        Files.createSymbolicLink(original, outside.resolve("src"));
        var redirected = catchThrowable(() -> recovered.verify(pin, snapshot));

        // Assert
        assertFailure(missing, Code.WORKSPACE_UNVERIFIED);
        assertFailure(changed, Code.WORKSPACE_UNVERIFIED);
        assertFailure(redirected, Code.WORKSPACE_UNVERIFIED);
        assertThat(Files.readAllBytes(outside.resolve("src/f"))).containsExactly((byte) 0);
    }

    @Test
    void obstructedStagingCannotPublishOrDeleteUnexpectedContents(@TempDir Path root) throws Exception {
        // Arrange
        var project = UUID.randomUUID();
        var key = new Key(project, UUID.randomUUID());
        var directory = Files.createDirectory(root.resolve(project.toString()));
        var staging = Files.createDirectory(directory.resolve(key.id() + ".part"));
        var sentinel = Files.writeString(staging.resolve("fixture"), "retain");
        var storage = new LocalArtifactBytes(root);
        var absent = new Key(project, UUID.randomUUID());

        // Act
        var promotion = catchThrowable(() -> storage.promote(key, new byte[0]));
        var cleanup = catchThrowable(() -> storage.reap(key));
        var absentCleanup = storage.reap(absent);

        // Assert
        assertFailure(promotion, Code.STORAGE_UNAVAILABLE);
        assertFailure(cleanup, Code.STORAGE_UNAVAILABLE);
        assertThat(promotion).hasCauseInstanceOf(IOException.class);
        assertThat(cleanup).hasCauseInstanceOf(IOException.class);
        assertThat(absentCleanup).isFalse();
        assertThat(Files.exists(directory.resolve(key.id().toString()))).isFalse();
        assertThat(Files.readString(sentinel)).isEqualTo("retain");
    }

    @Test
    void failedWorkspaceMaterializationRemovesStagingAndPreservesItsCause(@TempDir Path root) throws Exception {
        // Arrange
        var project = UUID.randomUUID();
        var pin = new Pin(UUID.randomUUID(), workspace(), new Key(project, UUID.randomUUID()));
        var parent = root.resolve("workspaces").resolve(project.toString());
        var snapshot = new Snapshot(workspace(), Map.of("x".repeat(300), "AA=="));

        // Act
        var failure = catchThrowable(() -> new LocalWorkspaceFiles(root).restore(pin, snapshot));

        // Assert
        assertFailure(failure, Code.WORKSPACE_UNVERIFIED);
        assertThat(failure).hasCauseInstanceOf(IOException.class);
        assertThat(snapshot.toString()).doesNotContain("AA==");
        try (var entries = Files.list(parent)) {
            assertThat(entries).isEmpty();
        }
    }

    private static Workspace workspace() { return new Workspace("demo/repo", "a".repeat(40), "main", 1); }

    private static void assertFailure(Throwable cause, Code expected) {
        assertThat(cause).isInstanceOfSatisfying(Failure.class, failure -> assertThat(failure.code()).isEqualTo(expected));
    }
}
