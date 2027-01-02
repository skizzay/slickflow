package ai.slickflow.agent.artifact.application;

import ai.slickflow.agent.artifact.application.port.in.ManageArtifacts;
import ai.slickflow.agent.artifact.application.port.in.VerifyWorkspace;
import ai.slickflow.agent.artifact.application.port.out.ArtifactBytes;
import ai.slickflow.agent.artifact.application.port.out.ArtifactCatalog;
import ai.slickflow.agent.artifact.application.port.out.ArtifactTransactions;
import ai.slickflow.agent.artifact.application.port.out.SnapshotCodec;
import ai.slickflow.agent.artifact.application.port.out.WorkspaceFiles;
import ai.slickflow.agent.artifact.domain.ArtifactState;
import ai.slickflow.agent.artifact.domain.ArtifactState.Code;
import ai.slickflow.agent.artifact.domain.ArtifactState.Failure;
import ai.slickflow.agent.artifact.domain.ArtifactState.Key;
import ai.slickflow.agent.artifact.domain.ArtifactState.Metadata;
import ai.slickflow.agent.artifact.domain.ArtifactState.Pin;
import ai.slickflow.agent.artifact.domain.ArtifactState.Snapshot;
import ai.slickflow.agent.artifact.domain.ArtifactState.Sweep;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import lombok.RequiredArgsConstructor;

import static ai.slickflow.agent.artifact.domain.ArtifactState.failure;

@RequiredArgsConstructor
public final class ArtifactService implements ManageArtifacts, VerifyWorkspace {
    private final ArtifactCatalog catalog;
    private final ArtifactBytes storage;
    private final SnapshotCodec codec;
    private final WorkspaceFiles workspaces;
    private final ArtifactTransactions transactions;

    @Override public Metadata promote(UUID project, Key key, String digest, byte[] content) {
        authorize(project, key);
        if (content == null || content.length > ArtifactState.MAX_BYTES) throw failure(Code.INVALID);
        var bytes = content.clone();
        var candidate = new Metadata(key, digest, bytes.length);
        verify(candidate, bytes);
        return transactions.required(() -> {
            catalog.lock(key);
            var existing = catalog.find(key);
            if (existing.isPresent()) {
                if (!candidate.equals(existing.get())) throw failure(Code.CONFLICT);
                checkedRead(candidate);
                return candidate;
            }
            storage.promote(key, bytes);
            catalog.insert(candidate);
            return candidate;
        });
    }

    @Override public byte[] read(UUID project, Key key) {
        authorize(project, key);
        var metadata = transactions.required(() -> catalog.find(key)).orElseThrow(() -> failure(Code.NOT_FOUND));
        return checkedRead(metadata);
    }

    @Override public Metadata capture(UUID project, Key key, Snapshot snapshot) {
        authorize(project, key);
        var bytes = codec.encode(snapshot);
        return promote(project, key, digest(bytes), bytes);
    }

    @Override public void pin(UUID project, Pin pin) {
        authorize(project, pin.snapshot());
        checkedSnapshot(pin);
        transactions.required(() -> {
            catalog.pin(pin);
            return null;
        });
    }

    @Override public Snapshot restore(UUID project, UUID runId) {
        var pin = transactions.required(() -> catalog.workspace(runId)).orElseThrow(() -> failure(Code.NOT_FOUND));
        authorize(project, pin.snapshot());
        var snapshot = checkedSnapshot(pin);
        transactions.required(() -> {
            catalog.lock(pin.snapshot());
            workspaces.restore(pin, snapshot);
            return null;
        });
        return snapshot;
    }

    @Override public void verifyIfPinned(UUID runId) {
        transactions.required(() -> catalog.workspace(runId)).ifPresent(pin ->
                workspaces.verify(pin, checkedSnapshot(pin)));
    }

    @Override public boolean reap(Key key) {
        return transactions.required(() -> {
            catalog.lock(key);
            return catalog.find(key).isEmpty() && storage.reap(key);
        });
    }

    @Override public Sweep sweep(UUID project, UUID after, int limit) {
        if (project == null || limit < 1 || limit > 100) throw failure(Code.INVALID);
        var candidates = storage.candidates(project, after, limit);
        int removed = 0;
        for (Key key : candidates) if (reap(key)) removed++;
        return new Sweep(candidates.isEmpty() ? after : candidates.getLast().id(), candidates.size(), removed);
    }

    private Snapshot checkedSnapshot(Pin pin) {
        try {
            var snapshot = codec.decode(read(pin.snapshot().projectId(), pin.snapshot()));
            if (!pin.workspace().equals(snapshot.workspace())) throw failure(Code.CONFLICT);
            return snapshot;
        } catch (Failure failure) {
            if (failure.code() == Code.STORAGE_UNAVAILABLE) throw failure;
            throw new Failure(Code.WORKSPACE_UNVERIFIED, failure);
        }
    }

    private byte[] checkedRead(Metadata metadata) {
        var bytes = storage.read(metadata.key()).orElseThrow(() -> failure(Code.NOT_FOUND));
        verify(metadata, bytes);
        return bytes;
    }

    private static void authorize(UUID project, Key key) {
        if (!key.projectId().equals(project)) throw failure(Code.NOT_FOUND);
    }

    private static void verify(Metadata metadata, byte[] bytes) {
        if (bytes.length != metadata.size() || !metadata.sha256().equals(digest(bytes)))
            throw failure(Code.DIGEST_MISMATCH);
    }

    private static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }
}
