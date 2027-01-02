package ai.slickflow.agent.session.adapter.out.persistence;

import ai.slickflow.agent.session.application.port.out.AgentStore;
import ai.slickflow.agent.session.domain.ApiState.Created;
import ai.slickflow.agent.session.domain.ApiState.SessionView;
import ai.slickflow.agent.session.domain.AgentState.Checkpoint;
import ai.slickflow.agent.session.domain.AgentState.Conflict;
import ai.slickflow.agent.session.domain.AgentState.Event;
import ai.slickflow.agent.session.domain.AgentState.Profile;
import ai.slickflow.agent.session.domain.AgentState.Run;
import ai.slickflow.agent.session.domain.AgentState.RunStatus;
import ai.slickflow.agent.session.domain.AgentState.Session;
import ai.slickflow.agent.session.domain.AgentState.StartRun;
import ai.slickflow.agent.session.domain.AgentState.Submission;
import ai.slickflow.agent.session.domain.AgentState.Unavailable;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** No remote calls in these transactions. The session lock orders all event writers. */
public final class JdbcAgentStore implements AgentStore {
    private final JdbcTemplate jdbc;
    private final JsonMapper json = new JsonMapper();
    private static final TypeReference<Map<String, String>> BODY_TYPE = new TypeReference<>() {};

    public JdbcAgentStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override public void create(Session session) {
        transaction();
        jdbc.update("insert into agent_session(id,project_id,owner_issuer,owner_subject,title,status) values (?,?,?,?,?,'OPEN')",
                session.id(), session.projectId(), session.ownerIssuer(), session.ownerSubject(), session.title());
    }
    @Override public Created createWithReceipt(Session candidate, UUID key, String digest) {
        transaction();
        var inserted = jdbc.query("""
                insert into command_receipt(caller_issuer,caller_subject,project_id,operation,idempotency_key,
                    request_digest,session_id,run_id,response_status)
                values (?,?,?,'CREATE_SESSION',?,?,?,null,201)
                on conflict (caller_issuer,caller_subject,project_id,operation,idempotency_key)
                    do nothing returning session_id
                """, (rs, row) -> rs.getObject(1, UUID.class), candidate.ownerIssuer(), candidate.ownerSubject(),
                candidate.projectId(), key, digest, candidate.id());
        if (!inserted.isEmpty()) {
            create(candidate);
            return new Created(candidate.id(), 0);
        }
        var rows = receipts(candidate.ownerIssuer(), candidate.ownerSubject(), candidate.projectId(), "CREATE_SESSION", key);
        if (rows.size() != 1) throw new Unavailable();
        var receipt = rows.getFirst();
        if (!receipt.digest().equals(digest)) throw new Conflict();
        if (receipt.status() != 201 || receipt.runId() != null) throw new Unavailable();
        var originals = jdbc.query("select * from agent_session where id=?", this::sessionRow, receipt.sessionId());
        if (originals.size() != 1) throw new Unavailable();
        var original = originals.getFirst();
        if (!original.projectId().equals(candidate.projectId())
                || !original.ownerIssuer().equals(candidate.ownerIssuer())
                || !original.ownerSubject().equals(candidate.ownerSubject())) throw new Unavailable();
        return new Created(original.id(), 0);
    }
    @Override public void install(Profile profile) {
        transaction();
        jdbc.update("insert into model_profile_revision(id,profile_key,revision,configuration,digest) values (?,?,?,?::jsonb,?)",
                profile.id(), profile.key(), profile.revision(), encode(profile.configuration()), profile.digest());
    }
    @Override public Session session(UUID id) {
        transaction();
        return one(jdbc.query("select * from agent_session where id=?", this::sessionRow, id));
    }
    @Override public SessionView view(UUID sessionId) {
        transaction();
        return one(jdbc.query("""
                select source.*, active.id as current_run_id from agent_session source
                left join agent_run active on active.session_id=source.id
                    and active.status not in ('SUCCEEDED','FAILED','CANCELLED')
                where source.id=?
                """, (rs, row) -> new SessionView(sessionRow(rs, row), rs.getObject("current_run_id", UUID.class)), sessionId));
    }
    @Override public Run run(UUID sessionId, UUID runId) {
        transaction();
        return one(jdbc.query("select * from agent_run where session_id=? and id=?", this::runRow, sessionId, runId));
    }
    @Override public Optional<Run> findRun(UUID runId) {
        transaction();
        return optional(jdbc.query("select * from agent_run where id=?", this::runRow, runId));
    }
    @Override public Optional<UUID> currentRun(UUID sessionId) {
        transaction();
        return optional(jdbc.query("""
                select id from agent_run where session_id=?
                    and status not in ('SUCCEEDED','FAILED','CANCELLED')
                """, (rs, row) -> rs.getObject(1, UUID.class), sessionId));
    }
    @Override public List<Event> events(UUID sessionId, long after, int limit) {
        transaction();
        return jdbc.query("select * from session_event where session_id=? and sequence>? order by sequence limit ?",
                (rs, row) -> new Event(rs.getLong("sequence"), rs.getObject("run_id", UUID.class),
                        rs.getString("type"), decode(rs.getString("payload"))), sessionId, after, limit);
    }
    @Override public Submission submit(StartRun command) {
        return submit(command, -1);
    }
    @Override public Optional<Submission> replay(StartRun command) {
        transaction();
        var session = lockSession(command.sessionId());
        owned(session, command);
        return replayLocked(command);
    }
    @Override public Submission submit(StartRun command, long expectedSessionVersion) {
        transaction();
        var session = lockSession(command.sessionId());
        owned(session, command);
        var replay = replayLocked(command);
        if (replay.isPresent()) return replay.get();
        if (expectedSessionVersion != -1 && session.version() != expectedSessionVersion) throw new Conflict();
        if (!"OPEN".equals(session.status())) throw new Conflict();
        long sequence = allocate(session);
        jdbc.update("""
                insert into agent_run(id,session_id,profile_revision_id,input_event_sequence,checkpoint_sequence,status,next_action)
                values (?,?,?,?,?,'QUEUED','PREPARE_CONTEXT')
                """, command.runId(), command.sessionId(), command.profileRevisionId(), sequence, sequence);
        event(command.sessionId(), command.runId(), sequence, "USER_INPUT", command.input());
        jdbc.update("""
                insert into command_receipt(caller_issuer,caller_subject,project_id,operation,idempotency_key,request_digest,
                session_id,run_id,response_status) values (?,?,?,'START_RUN',?,?,?,?,202)
                """, command.callerIssuer(), command.callerSubject(), command.projectId(), command.idempotencyKey(),
                command.requestDigest(), command.sessionId(), command.runId());
        return new Submission(command.runId(), sequence, false);
    }
    @Override public Run checkpoint(Checkpoint command) {
        transaction();
        var session = lockSession(command.sessionId());
        var current = one(jdbc.query("select * from agent_run where session_id=? and id=? for update",
                this::runRow, command.sessionId(), command.runId()));
        if (current.version() != command.expectedVersion() || current.status().terminal()) throw new Conflict();
        if (Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists(select 1 from dispatch_admission where run_id = ?)
                """, Boolean.class, current.id()))) throw new Conflict();
        return writeCheckpoint(session, command);
    }

    Run lockRun(UUID id) {
        return one(jdbc.query("select * from agent_run where id=? for update", this::runRow, id));
    }

    Run writeCheckpoint(Session session, Checkpoint command) {
        long sequence = allocate(session);
        event(command.sessionId(), command.runId(), sequence, command.eventType(), command.payload());
        jdbc.update("""
                update agent_run set checkpoint_sequence=?,status=?,next_action=?,version=version+1,updated_at=current_timestamp
                where session_id=? and id=?
                """, sequence, command.status().name(), command.nextAction(), command.sessionId(), command.runId());
        return run(command.sessionId(), command.runId());
    }
    Session lockSession(UUID id) {
        return one(jdbc.query("select * from agent_session where id=? for update", this::sessionRow, id));
    }
    private Optional<Submission> replayLocked(StartRun command) {
        var receipt = optional(receipts(command.callerIssuer(), command.callerSubject(), command.projectId(),
                "START_RUN", command.idempotencyKey()));
        if (receipt.isEmpty()) return Optional.empty();
        var originalReceipt = receipt.get();
        if (!originalReceipt.digest().equals(command.requestDigest())
                || !originalReceipt.sessionId().equals(command.sessionId())) throw new Conflict();
        if (originalReceipt.runId() == null || originalReceipt.status() != 202) throw new Unavailable();
        var originals = jdbc.query("select * from agent_run where session_id=? and id=?", this::runRow,
                originalReceipt.sessionId(), originalReceipt.runId());
        if (originals.size() != 1) throw new Unavailable();
        var original = originals.getFirst();
        if (!command.profileRevisionId().equals(jdbc.queryForObject(
                "select profile_revision_id from agent_run where id=?", UUID.class, original.id()))
                || jdbc.queryForObject("""
                    select count(*) from session_event where session_id=? and sequence=? and run_id=? and type='USER_INPUT'
                    """, Integer.class, original.sessionId(), original.inputEventSequence(), original.id()) != 1)
            throw new Unavailable();
        return Optional.of(new Submission(original.id(), original.inputEventSequence(), true));
    }
    private List<Receipt> receipts(String issuer, String subject, UUID projectId, String operation, UUID key) {
        return jdbc.query("""
                select request_digest,session_id,run_id,response_status from command_receipt
                where caller_issuer=? and caller_subject=? and project_id=? and operation=? and idempotency_key=?
                """, (rs, row) -> new Receipt(rs.getString(1), rs.getObject(2, UUID.class),
                rs.getObject(3, UUID.class), rs.getInt(4)), issuer, subject, projectId, operation, key);
    }
    private static void owned(Session session, StartRun command) {
        if (!session.projectId().equals(command.projectId()) || !session.ownerIssuer().equals(command.callerIssuer())
                || !session.ownerSubject().equals(command.callerSubject())) throw new Conflict();
    }
    private long allocate(Session session) {
        jdbc.update("""
                update agent_session set next_event_sequence=next_event_sequence+1,version=version+1,updated_at=current_timestamp where id=?
                """, session.id());
        return session.nextEventSequence();
    }
    private void event(UUID sessionId, UUID runId, long sequence, String type, Map<String, String> payload) {
        String body = encode(payload);
        jdbc.update("insert into session_event(session_id,sequence,run_id,type,payload_schema_version,payload) values (?,?,?,?,1,?::jsonb)",
                sessionId, sequence, runId, type, body);
        jdbc.update("insert into outbox(id,session_id,run_id,event_sequence,event_type,payload,status) values (?,?,?,?,?,?::jsonb,'PENDING')",
                UUID.randomUUID(), sessionId, runId, sequence, type, body);
    }
    private Session sessionRow(ResultSet rs, int row) throws SQLException {
        return new Session(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
                rs.getString("owner_issuer"), rs.getString("owner_subject"), rs.getString("title"),
                rs.getString("status"), rs.getLong("version"), rs.getLong("next_event_sequence"));
    }
    Run runRow(ResultSet rs, int row) throws SQLException {
        var activeProfile = rs.getObject("active_profile_revision_id", UUID.class);
        return new Run(rs.getObject("id", UUID.class), rs.getObject("session_id", UUID.class),
                activeProfile == null ? rs.getObject("profile_revision_id", UUID.class) : activeProfile,
                rs.getLong("input_event_sequence"),
                rs.getLong("checkpoint_sequence"), RunStatus.valueOf(rs.getString("status")),
                rs.getString("next_action"), rs.getLong("version"));
    }
    String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (RuntimeException failure) { throw new Unavailable(); }
    }
    Map<String, String> decode(String value) {
        try { return json.readValue(value, BODY_TYPE); }
        catch (RuntimeException failure) { throw new Unavailable(); }
    }
    static <T> T one(List<T> rows) { if (rows.size() != 1) throw new Conflict(); return rows.getFirst(); }
    static <T> Optional<T> optional(List<T> rows) {
        if (rows.size() > 1) throw new Unavailable();
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }
    static void transaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Agent store requires an imperative transaction");
    }
    private record Receipt(String digest, UUID sessionId, UUID runId, int status) {}
}
