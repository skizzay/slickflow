package ai.slickflow.agent.session.adapter.out.persistence;

import ai.slickflow.agent.session.application.port.out.TurnStore;
import ai.slickflow.agent.session.application.port.out.RunCommands;
import ai.slickflow.agent.session.domain.RunControl;
import ai.slickflow.agent.session.domain.RunControl.Accepted;
import ai.slickflow.agent.session.domain.RunControl.Action;
import ai.slickflow.agent.session.domain.RunControl.Command;
import ai.slickflow.agent.session.domain.RunControl.Transition;
import ai.slickflow.agent.session.domain.AgentState.Checkpoint;
import ai.slickflow.agent.session.domain.AgentState.Conflict;
import ai.slickflow.agent.session.domain.AgentState.Run;
import ai.slickflow.agent.session.domain.AgentState.RunStatus;
import ai.slickflow.agent.session.domain.AgentState.Session;
import ai.slickflow.agent.session.domain.TurnExecution.Claim;
import ai.slickflow.agent.session.domain.TurnExecution.Context;
import ai.slickflow.agent.session.domain.TurnExecution.Failure;
import ai.slickflow.agent.session.domain.TurnExecution.Intent;
import ai.slickflow.agent.session.domain.TurnExecution.Output;
import ai.slickflow.agent.session.domain.TurnExecution.PriorTurn;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

import static ai.slickflow.agent.session.adapter.out.persistence.JdbcAgentStore.one;
import static ai.slickflow.agent.session.adapter.out.persistence.JdbcAgentStore.optional;
import static ai.slickflow.agent.session.adapter.out.persistence.JdbcAgentStore.transaction;

/** Fenced execution writes reuse the session store's transaction, locks and checkpoint writer. */
public final class JdbcTurnStore implements TurnStore, RunCommands {
    private final JdbcTemplate jdbc;
    private final JdbcAgentStore sessions;

    public JdbcTurnStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        sessions = new JdbcAgentStore(jdbc);
    }

    @Override public Optional<Claim> claim(UUID owner) {
        transaction();
        var slot = lockAdmission();
        if (slot.runId() != null) {
            if (!leaseLive(slot, 0)) markExpired(slot);
            return Optional.empty();
        }
        // Coordinate with session mutations using the same session-before-run lock order.
        var next = optional(jdbc.query("""
                select candidate.* from agent_run candidate
                join agent_session session on session.id=candidate.session_id
                where candidate.status='QUEUED' and candidate.next_action='PREPARE_CONTEXT' and session.status='OPEN'
                order by candidate.created_at, candidate.id limit 1
                """, sessions::runRow));
        if (next.isEmpty()) return Optional.empty();
        var candidate = next.get();
        var session = sessions.lockSession(candidate.sessionId());
        var current = sessions.lockRun(candidate.id());
        if (!"OPEN".equals(session.status()) || current.status() != RunStatus.QUEUED
                || !"PREPARE_CONTEXT".equals(current.nextAction())) return Optional.empty();
        String exhausted = jdbc.queryForObject("""
                select case when execution_deadline <= clock_timestamp() then 'WALL_TIME_BUDGET'
                            when dispatch_attempts >= 2 then 'CLAIM_BUDGET' end
                from agent_run where id=?
                """, String.class, current.id());
        if (exhausted != null) {
            recordFailure(session, current, Failure.valueOf(exhausted));
            return Optional.empty();
        }
        var budget = jdbc.queryForObject("""
                update agent_run set status='RUNNING',next_action='INFER',version=version+1,
                    dispatch_attempts=dispatch_attempts+1,
                    execution_deadline=coalesce(execution_deadline,clock_timestamp() + interval '300 seconds'),
                    updated_at=clock_timestamp() where id=? returning execution_deadline
                """, OffsetDateTime.class, current.id());
        var admitted = one(jdbc.query("""
                update dispatch_admission set run_id=?,lease_owner=?,
                    lease_expires_at=least(clock_timestamp() + interval '150 seconds',?::timestamptz),fence=fence+1
                where singleton returning run_id,lease_owner,lease_expires_at,fence
                """, this::admissionRow, current.id(), owner, budget));
        return Optional.of(new Claim(sessions.run(current.sessionId(), current.id()), owner, admitted.fence(), admitted.expires()));
    }

    @Override public Context context(Claim claim) {
        transaction();
        var run = claim.run();
        String input = jdbc.queryForObject("""
                select payload from session_event
                where session_id=? and sequence=? and run_id=? and type='USER_INPUT'
                """, String.class, run.sessionId(), run.inputEventSequence(), run.id());
        var history = jdbc.query("""
                select request.payload as input, answer.payload->>'content' as output
                from agent_run prior
                join session_event request on request.session_id=prior.session_id and request.run_id=prior.id
                    and request.sequence=prior.input_event_sequence and request.type='USER_INPUT'
                join session_event answer on answer.session_id=prior.session_id and answer.run_id=prior.id
                    and answer.sequence=prior.checkpoint_sequence and answer.type='ASSISTANT_OUTPUT'
                where prior.session_id=? and prior.status='SUCCEEDED' and prior.input_event_sequence<?
                order by prior.input_event_sequence desc limit 20
                """, (rs, row) -> new PriorTurn(prompt(rs.getString("input")), rs.getString("output")),
                run.sessionId(), run.inputEventSequence());
        return new Context(prompt(input), history);
    }

    @Override public boolean prepare(Claim claim, Intent intent) {
        transaction();
        var locked = lockClaim(claim);
        if (locked.run().status() != RunStatus.RUNNING) return false;
        if (!claim.run().profileRevisionId().equals(intent.profile().id()) || !claim.deadline().equals(intent.deadline())
                || !intent.profile().fingerprint().equals(jdbc.queryForObject(
                        "select digest from model_profile_revision where id=?", String.class, intent.profile().id())))
            throw new Conflict();
        if (!leaseLive(locked.admission(), intent.requiredLeaseMillis())) return false;
        var manifest = sessions.encode(Map.of("schemaVersion", 1, "stepLimit", 1,
                "deadline", intent.deadline().toString(), "profile", intent.profile(), "messages", intent.messages(),
                "tools", List.of(), "jsonObject", false));
        jdbc.update("""
                insert into run_step(id,run_id,ordinal,attempt,kind,status,input_manifest)
                values (?,?,1,1,'INFERENCE','RUNNING',?)
                """, intent.stepId(), claim.run().id(), manifest);
        requireLive(locked.admission());
        return true;
    }

    @Override public void succeed(Claim claim, Intent intent, Output output) {
        transaction();
        var locked = lockClaim(claim);
        var run = locked.run();
        if (run.status() == RunStatus.CANCELLING) {
            if (!Boolean.TRUE.equals(jdbc.queryForObject("""
                    select exists(select 1 from run_step where id=? and run_id=? and status='RUNNING')
                    """, Boolean.class, intent.stepId(), run.id()))) throw new Conflict();
            finishControl(locked.session(), run, RunControl.cancelled(), "COMPLETION_SETTLED");
            release(locked.admission());
            return;
        }
        var updated = sessions.writeCheckpoint(locked.session(), new Checkpoint(run.sessionId(), run.id(),
                run.version(), RunStatus.SUCCEEDED, "NONE", "ASSISTANT_OUTPUT",
                Map.of("content", output.content(), "promptTokens", Long.toString(output.promptTokens()),
                        "completionTokens", Long.toString(output.completionTokens()))));
        if (jdbc.update("""
                update run_step set status='SUCCEEDED',result_reference=?,updated_at=clock_timestamp()
                where id=? and run_id=? and status='RUNNING'
                """, Long.toString(updated.checkpointSequence()), intent.stepId(), claim.run().id()) != 1)
            throw new Conflict();
        release(locked.admission());
    }

    @Override public void fail(Claim claim, Failure reason) {
        transaction();
        var locked = lockClaim(claim);
        var run = locked.run();
        if (reason.requiresReconciliation()) {
            recordFailure(locked.session(), run, reason);
            requireLive(locked.admission());
            return;
        }
        if (run.status() == RunStatus.CANCELLING)
            finishControl(locked.session(), run, RunControl.cancelled(),
                    hasInference(run.id()) ? reason.name() : "CONTROL_BEFORE_INFERENCE");
        else if ((run.status() == RunStatus.PAUSING || reason == Failure.WORKSPACE_UNVERIFIED)
                && !hasInference(run.id()))
            finishControl(locked.session(), run, RunControl.paused(),
                    reason == Failure.WORKSPACE_UNVERIFIED ? reason.name() : "CONTROL_BEFORE_INFERENCE");
        else recordFailure(locked.session(), run, reason);
        release(locked.admission());
    }

    @Override public Optional<Accepted> replayControl(Command command) {
        transaction();
        var request = command.request();
        return optional(jdbc.query("""
                select run_id,request_digest,response_version,response_run_status from command_receipt
                where caller_issuer=? and caller_subject=? and project_id=? and operation=? and idempotency_key=?
                """, (row, index) -> {
                    if (!request.runId().equals(row.getObject(1, UUID.class))
                            || !command.digest().equals(row.getString(2))) throw new Conflict();
                    return new Accepted(request.runId(), RunStatus.valueOf(row.getString(4)), row.getLong(3));
                }, command.issuer(), command.subject(), command.projectId(), operation(command), request.key()));
    }

    @Override public Accepted control(Command command) {
        transaction();
        var slot = lockAdmission();
        var session = sessions.lockSession(command.sessionId());
        var request = command.request();
        var run = sessions.lockRun(request.runId());
        if (!session.id().equals(run.sessionId()) || !session.projectId().equals(command.projectId())
                || !session.ownerIssuer().equals(command.issuer()) || !session.ownerSubject().equals(command.subject()))
            throw new Conflict();
        var replay = replayControl(command);
        if (replay.isPresent()) return replay.get();
        if (run.version() != request.version() || !"OPEN".equals(session.status())) throw new Conflict();
        if ((run.status() == RunStatus.RUNNING || settling(run) || run.status() == RunStatus.RECONCILING)
                && !run.id().equals(slot.runId())) throw new Conflict();
        if (request.action() == Action.CANCEL && "RECONCILE_CANCEL".equals(run.nextAction())) throw new Conflict();
        var transition = RunControl.decide(request.action(), run.status());
        if (request.action() == Action.RESUME) {
            if (run.id().equals(slot.runId()) || hasInference(run.id())) throw new Conflict();
            if (request.profileId() != null)
                jdbc.update("update agent_run set active_profile_revision_id=? where id=?", request.profileId(), run.id());
        }
        var updated = writeTransition(session, run, transition, transition.audit(command, run.profileRevisionId()));
        jdbc.update("""
                insert into command_receipt(caller_issuer,caller_subject,project_id,operation,idempotency_key,request_digest,
                    session_id,run_id,response_version,response_run_status,response_status)
                values (?,?,?,?,?,?,?,?,?,?,202)
                """, command.issuer(), command.subject(), command.projectId(), operation(command), request.key(),
                command.digest(), session.id(), run.id(), updated.version(), updated.status().name());
        return new Accepted(run.id(), updated.status(), updated.version());
    }

    private static String operation(Command command) { return "CONTROL_" + command.request().action().name(); }

    private void markExpired(Admission slot) {
        var run = sessions.findRun(slot.runId()).orElseThrow(Conflict::new);
        var session = sessions.lockSession(run.sessionId());
        var current = sessions.lockRun(run.id());
        if (current.status() != RunStatus.RUNNING && !settling(current)) return;
        // Admission serializes this observation with every committed inference intent.
        if (hasInference(run.id())) {
            recordFailure(session, current, Failure.LEASE_EXPIRED);
            return;
        }
        var transition = current.status() == RunStatus.CANCELLING ? RunControl.cancelled() : RunControl.paused();
        finishControl(session, current, transition, Failure.LEASE_EXPIRED_BEFORE_INFERENCE.name());
        clearAdmission(slot, true);
    }

    private boolean hasInference(UUID runId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists(select 1 from run_step where run_id=? and kind='INFERENCE')
                """, Boolean.class, runId));
    }

    private void finishControl(Session session, Run run, Transition transition, String reason) {
        writeTransition(session, run, transition, Map.of("reason", reason));
        if (transition.status() == RunStatus.CANCELLED) finishStep(run.id(), "CANCELLED");
    }

    private void recordFailure(Session session, Run run, Failure reason) {
        boolean uncertain = reason.requiresReconciliation();
        String next = switch (run.status()) {
            case CANCELLING -> "RECONCILE_CANCEL";
            case PAUSING -> "RECONCILE_PAUSE";
            default -> "RECONCILE";
        };
        writeTransition(session, run, uncertain ? new Transition(RunStatus.RECONCILING, next, "RUN_RECONCILING")
                : new Transition(RunStatus.FAILED, "NONE", "RUN_FAILED"), Map.of("reason", reason.name()));
        finishStep(run.id(), uncertain ? "RECONCILING" : "FAILED");
    }

    private Run writeTransition(Session session, Run run, Transition transition, Map<String, String> payload) {
        return sessions.writeCheckpoint(session, new Checkpoint(session.id(), run.id(), run.version(),
                transition.status(), transition.next(), transition.event(), payload));
    }

    private void finishStep(UUID runId, String status) {
        jdbc.update("""
                update run_step set status=?,updated_at=clock_timestamp() where run_id=? and status='RUNNING'
                """, status, runId);
    }

    private static boolean settling(Run run) {
        return run.status() == RunStatus.PAUSING || run.status() == RunStatus.CANCELLING;
    }

    private LockedClaim lockClaim(Claim claim) {
        var slot = lockAdmission();
        if (!claim.run().id().equals(slot.runId()) || !claim.owner().equals(slot.owner())
                || claim.fence() != slot.fence() || !claim.deadline().equals(slot.expires())) throw new Conflict();
        var session = sessions.lockSession(claim.run().sessionId());
        var current = sessions.lockRun(claim.run().id());
        // The only allowed intervening changes are pause, cancel, or cancel after pause.
        long changes = current.version() - claim.run().version();
        boolean pending = settling(current) && changes >= 1 && changes <= 2
                && current.profileRevisionId().equals(claim.run().profileRevisionId());
        if (!pending && (!current.equals(claim.run()) || current.status() != RunStatus.RUNNING)) throw new Conflict();
        requireLive(slot);
        return new LockedClaim(session, slot, current);
    }

    private Admission lockAdmission() {
        return one(jdbc.query("select * from dispatch_admission where singleton for update", this::admissionRow));
    }

    private Admission admissionRow(ResultSet rs, int row) throws SQLException {
        var expiry = rs.getObject("lease_expires_at", OffsetDateTime.class);
        return new Admission(rs.getObject("run_id", UUID.class), rs.getObject("lease_owner", UUID.class),
                expiry == null ? null : expiry.toInstant(), rs.getLong("fence"));
    }

    private boolean leaseLive(Admission slot, long reserveMillis) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists(select 1 from dispatch_admission where singleton and fence=?
                    and lease_expires_at > clock_timestamp() + (? * interval '1 millisecond'))
                """, Boolean.class, slot.fence(), reserveMillis));
    }

    private void requireLive(Admission slot) {
        if (!leaseLive(slot, 0)) throw new Conflict();
    }

    private void release(Admission slot) {
        clearAdmission(slot, false);
    }

    private void clearAdmission(Admission slot, boolean expired) {
        if (jdbc.update("""
                update dispatch_admission set run_id=null, lease_owner=null, lease_expires_at=null
                where singleton and fence=? and (lease_expires_at <= clock_timestamp())=?
                """, slot.fence(), expired) != 1) throw new Conflict();
    }

    private String prompt(String body) {
        var fields = sessions.decode(body);
        if (fields.size() == 1 && fields.containsKey("message")) return fields.get("message");
        return fields.isEmpty() ? "" : sessions.encode(new TreeMap<>(fields));
    }

    private record Admission(UUID runId, UUID owner, Instant expires, long fence) {}
    private record LockedClaim(Session session, Admission admission, Run run) {}
}
