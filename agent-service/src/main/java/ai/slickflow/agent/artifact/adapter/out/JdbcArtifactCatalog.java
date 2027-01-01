package ai.slickflow.agent.artifact.adapter.out;

import ai.slickflow.agent.artifact.application.port.out.ArtifactCatalog;
import ai.slickflow.agent.artifact.domain.ArtifactState.Code;
import ai.slickflow.agent.artifact.domain.ArtifactState.Key;
import ai.slickflow.agent.artifact.domain.ArtifactState.Metadata;
import ai.slickflow.agent.artifact.domain.ArtifactState.Pin;
import ai.slickflow.agent.artifact.domain.ArtifactState.Workspace;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static ai.slickflow.agent.artifact.domain.ArtifactState.failure;

@RequiredArgsConstructor
public final class JdbcArtifactCatalog implements ArtifactCatalog {
    private final JdbcTemplate jdbc;

    @Override public void lock(Key key) {
        if (!TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Artifact locking requires an imperative transaction");
        jdbc.query("select pg_advisory_xact_lock(hashtextextended(?::text, 188))",
                result -> null, key.projectId() + "/" + key.id());
    }

    @Override public Optional<Metadata> find(Key key) {
        return jdbc.query("select sha256,size_bytes from artifact where project_id=? and id=?",
                (row, index) -> new Metadata(key, row.getString(1), row.getLong(2)), key.projectId(), key.id())
                .stream().findFirst();
    }

    @Override public void insert(Metadata metadata) {
        jdbc.update("insert into artifact(project_id,id,sha256,size_bytes) values (?,?,?,?)",
                metadata.key().projectId(), metadata.key().id(), metadata.sha256(), metadata.size());
    }

    @Override public void pin(Pin pin) {
        var target = jdbc.query("""
                select run.session_id,run.status from agent_run run join agent_session session on session.id=run.session_id
                where run.id=? and session.project_id=? for update of run
                """, (row, index) -> new Target(row.getObject(1, UUID.class), row.getString(2)),
                pin.runId(), pin.snapshot().projectId()).stream().findFirst().orElseThrow(() -> failure(Code.NOT_FOUND));
        if (!"PAUSED".equals(target.status()) && !"QUEUED".equals(target.status())) throw failure(Code.CONFLICT);
        var workspace = pin.workspace();
        jdbc.update("""
                insert into run_workspace(run_id,session_id,project_id,snapshot_id,repository,commit_id,branch,generation)
                values (?,?,?,?,?,?,?,?) on conflict (run_id) do nothing
                """, pin.runId(), target.session(), pin.snapshot().projectId(), pin.snapshot().id(),
                workspace.repository(), workspace.commit(), workspace.branch(), workspace.generation());
        if (workspace(pin.runId()).filter(pin::equals).isEmpty()) throw failure(Code.CONFLICT);
    }

    @Override public Optional<Pin> workspace(UUID runId) {
        return jdbc.query("""
                select project_id,snapshot_id,repository,commit_id,branch,generation from run_workspace where run_id=?
                """, (row, index) -> new Pin(runId,
                new Workspace(row.getString(3), row.getString(4), row.getString(5), row.getLong(6)),
                new Key(row.getObject(1, UUID.class), row.getObject(2, UUID.class))), runId).stream().findFirst();
    }

    private record Target(UUID session, String status) {}
}
