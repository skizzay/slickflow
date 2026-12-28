package ai.slickflow.agent.session;

import ai.slickflow.agent.AgentDatabaseMigrator;
import ai.slickflow.agent.session.adapter.out.persistence.JdbcAgentStore;
import ai.slickflow.agent.session.adapter.out.persistence.JdbcAgentTransactions;
import ai.slickflow.agent.session.application.AgentSessionService;
import ai.slickflow.agent.session.application.port.in.AgentSessions;
import ai.slickflow.agent.session.domain.AgentState.Checkpoint;
import ai.slickflow.agent.session.domain.AgentState.Conflict;
import ai.slickflow.agent.session.domain.AgentState.Event;
import ai.slickflow.agent.session.domain.AgentState.Profile;
import ai.slickflow.agent.session.domain.AgentState.Run;
import ai.slickflow.agent.session.domain.AgentState.RunStatus;
import ai.slickflow.agent.session.domain.AgentState.Session;
import ai.slickflow.agent.session.domain.AgentState.StartRun;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/** Disposable real PostgreSQL only; no production database or inference provider. */
class SessionPersistenceIntegrationTest {
    private final String adminUrl = System.getenv("SLICKFLOW_DB_URL");
    private final String adminUser = System.getenv("SLICKFLOW_DB_USER");
    private final String adminPassword = System.getenv("SLICKFLOW_DB_PASSWORD");
    private String database;
    private String ownerRole;
    private String runtimeRole;
    private String runtimePassword;
    private String url;
    private JdbcTemplate jdbc;
    private TransactionTemplate transactions;
    private AgentSessions sessions;
    private Session session;
    private Profile profile;

    @BeforeEach
    void createDisposableOwnedDatabase() throws Exception {
        assertThat(adminUrl).as("Use disposable PostgreSQL through scripts/verify-bootstrap.sh").isNotBlank();
        var suffix = UUID.randomUUID().toString().replace("-", "");
        database = "agent_session_" + suffix;
        ownerRole = "agent_owner_" + suffix;
        runtimeRole = "agent_runtime_" + suffix;
        var ownerPassword = UUID.randomUUID().toString();
        runtimePassword = UUID.randomUUID().toString();
        try (var connection = DriverManager.getConnection(adminUrl, adminUser, adminPassword);
             var sql = connection.createStatement()) {
            sql.execute("create role " + ownerRole + " login password '" + ownerPassword + "'");
            sql.execute("create role " + runtimeRole + " login password '" + runtimePassword + "'");
            sql.execute("create database " + database + " owner " + ownerRole);
        }
        url = adminUrl.substring(0, adminUrl.lastIndexOf('/') + 1) + database + "?currentSchema=agent";
        var owner = new DriverManagerDataSource(url, ownerRole, ownerPassword);
        AgentDatabaseMigrator.migrate(owner, url, runtimeRole);
        var runtime = new DriverManagerDataSource(url, runtimeRole, runtimePassword);
        jdbc = new JdbcTemplate(runtime);
        var manager = new JdbcTransactionManager(runtime);
        transactions = new TransactionTemplate(manager);
        sessions = new AgentSessionService(new JdbcAgentStore(jdbc), new JdbcAgentTransactions(manager));
        session = new Session(UUID.randomUUID(), UUID.randomUUID(), "fixture-issuer", "fixture-owner",
                "Disposable session", "OPEN", 0, 1);
        profile = new Profile(UUID.randomUUID(), "fixture-model", 1,
                Map.of("endpoint", "fixture-only"), "a".repeat(64));
        sessions.create(session);
        sessions.install(profile);
    }

    @AfterEach
    void removeOnlyDisposableDatabaseAndRoles() throws Exception {
        if (database == null) return;
        try (var connection = DriverManager.getConnection(adminUrl, adminUser, adminPassword);
             var sql = connection.createStatement()) {
            sql.execute("drop database if exists " + database + " with (force)");
            if (runtimeRole != null) sql.execute("drop role if exists " + runtimeRole);
            if (ownerRole != null) sql.execute("drop role if exists " + ownerRole);
        }
    }

    @Test
    void submissionPersistsAtomicPinsReceiptEventAndOutboxAndSurvivesAdapterRestart() {
        // Arrange
        var command = command(session, UUID.randomUUID(), "b".repeat(64));
        var runtime = new DriverManagerDataSource(url, runtimeRole, runtimePassword);

        // Act
        var submitted = sessions.submit(command);
        var restarted = new AgentSessionService(new JdbcAgentStore(new JdbcTemplate(runtime)),
                new JdbcAgentTransactions(new JdbcTransactionManager(runtime)));
        var reloaded = restarted.run(session.id(), command.runId());

        // Assert
        assertThat(submitted.runId()).isEqualTo(command.runId());
        assertThat(submitted.inputEventSequence()).isEqualTo(1);
        assertThat(submitted.replayed()).isFalse();
        assertThat(count("agent_run")).isEqualTo(1);
        assertThat(count("session_event")).isEqualTo(1);
        assertThat(count("command_receipt")).isEqualTo(1);
        assertThat(count("outbox")).isEqualTo(1);
        assertThat(reloaded.sessionId()).isEqualTo(session.id());
        assertThat(reloaded.profileRevisionId()).isEqualTo(profile.id());
        assertThat(reloaded.inputEventSequence()).isEqualTo(1);
        assertThat(reloaded.checkpointSequence()).isEqualTo(1);
        assertThat(reloaded.status()).isEqualTo(RunStatus.QUEUED);
        assertThat(reloaded.nextAction()).isEqualTo("PREPARE_CONTEXT");
        assertThat(reloaded.version()).isZero();
        assertThat(restarted.events(session.id(), 0, 100)).singleElement()
                .satisfies(event -> assertThat(event.payload()).isEqualTo(command.input()));
        assertThat(restarted.session(session.id()).ownerSubject()).isEqualTo(session.ownerSubject());
    }

    @Test
    void exactCommandReplayReturnsOriginalResultAndConflictingReuseDoesNotAppend() {
        // Arrange
        var key = UUID.randomUUID();
        var command = command(session, key, "b".repeat(64));
        var submitted = sessions.submit(command);
        var retryWithNewServerRunId = command(session, key, command.requestDigest());
        var conflicting = command(session, key, "c".repeat(64));

        // Act
        var replay = sessions.submit(retryWithNewServerRunId);
        var failure = catchThrowable(() -> sessions.submit(conflicting));

        // Assert
        assertThat(replay.runId()).isEqualTo(submitted.runId());
        assertThat(replay.inputEventSequence()).isEqualTo(submitted.inputEventSequence());
        assertThat(replay.replayed()).isTrue();
        assertThat(failure).isInstanceOf(Conflict.class);
        assertThat(count("agent_run")).isEqualTo(1);
        assertThat(count("session_event")).isEqualTo(1);
        assertThat(count("command_receipt")).isEqualTo(1);
        assertThat(count("outbox")).isEqualTo(1);
    }

    @Test
    void callerRollbackRemovesReceiptRunEventAndOutboxTogether() {
        // Arrange
        var command = command(session, UUID.randomUUID(), "b".repeat(64));

        // Act
        var failure = catchThrowable(() -> transactions.executeWithoutResult(status -> {
            sessions.submit(command);
            throw new IllegalStateException("fixture rollback");
        }));

        // Assert
        assertThat(failure).isInstanceOf(IllegalStateException.class).hasMessage("fixture rollback");
        assertThat(count("agent_run")).isZero();
        assertThat(count("session_event")).isZero();
        assertThat(count("command_receipt")).isZero();
        assertThat(count("outbox")).isZero();
        assertThat(sessions.session(session.id()).nextEventSequence()).isEqualTo(1);
    }

    @Test
    void rolledBackSubmissionCanReuseItsIdempotencyKey() {
        // Arrange
        var command = command(session, UUID.randomUUID(), "b".repeat(64));
        transactions.executeWithoutResult(status -> {
            sessions.submit(command);
            status.setRollbackOnly();
        });

        // Act
        var submitted = sessions.submit(command);

        // Assert
        assertThat(submitted.replayed()).isFalse();
        assertThat(submitted.inputEventSequence()).isEqualTo(1);
        assertThat(count("command_receipt")).isEqualTo(1);
    }

    @Test
    void rejectedProfileReferenceRollsBackSequenceAndEverySubmissionWrite() {
        // Arrange
        var command = new StartRun(session.id(), UUID.randomUUID(), UUID.randomUUID(), session.projectId(),
                session.ownerIssuer(), session.ownerSubject(), UUID.randomUUID(), "b".repeat(64), Map.of());

        // Act
        var failure = catchThrowable(() -> sessions.submit(command));

        // Assert
        assertThat(failure).isInstanceOf(Conflict.class);
        assertThat(count("agent_run")).isZero();
        assertThat(count("session_event")).isZero();
        assertThat(count("command_receipt")).isZero();
        assertThat(count("outbox")).isZero();
        assertThat(sessions.session(session.id()).nextEventSequence()).isEqualTo(1);
    }

    @Test
    void nonterminalRunExcludesAnotherRunAndTerminalCheckpointReleasesTheSession() {
        // Arrange
        var first = sessions.submit(command(session, UUID.randomUUID(), "b".repeat(64)));
        sessions.checkpoint(checkpoint(first.runId(), 0, RunStatus.PAUSED));
        var nextCommand = command(session, UUID.randomUUID(), "c".repeat(64));

        // Act
        var pausedConflict = catchThrowable(() -> sessions.submit(nextCommand));
        var terminal = sessions.checkpoint(checkpoint(first.runId(), 1, RunStatus.SUCCEEDED));
        var second = sessions.submit(nextCommand);
        var terminalConflict = catchThrowable(() -> sessions.checkpoint(checkpoint(first.runId(), 2, RunStatus.RUNNING)));

        // Assert
        assertThat(pausedConflict).isInstanceOf(Conflict.class);
        assertThat(terminal.version()).isEqualTo(2);
        assertThat(second.runId()).isNotEqualTo(first.runId());
        assertThat(count("agent_run")).isEqualTo(2);
        assertThat(terminalConflict).isInstanceOf(Conflict.class);
    }

    @Test
    void staleCheckpointVersionCannotAppendAnEventOrChangeCommittedState() {
        // Arrange
        var submitted = sessions.submit(command(session, UUID.randomUUID(), "b".repeat(64)));
        var committed = sessions.checkpoint(checkpoint(submitted.runId(), 0, RunStatus.RUNNING));
        var stale = checkpoint(submitted.runId(), 0, RunStatus.CANCELLED);

        // Act
        var failure = catchThrowable(() -> sessions.checkpoint(stale));

        // Assert
        assertThat(committed.version()).isEqualTo(1);
        assertThat(failure).isInstanceOf(Conflict.class);
        assertThat(sessions.run(session.id(), submitted.runId())).isEqualTo(committed);
        assertThat(sessions.events(session.id(), 0, 100)).extracting(Event::sequence).containsExactly(1L, 2L);
    }

    @Test
    void invalidPersistedEventRollsBackCheckpointAndAllocatedSequence() {
        // Arrange
        var submitted = sessions.submit(command(session, UUID.randomUUID(), "b".repeat(64)));
        var before = sessions.run(session.id(), submitted.runId());
        // Java/JSON permit NUL; PostgreSQL jsonb rejects it after sequence allocation.
        var invalid = new Checkpoint(session.id(), submitted.runId(), 0, RunStatus.RUNNING,
                "FIXTURE_NEXT", "FIXTURE_CHECKPOINT", Map.of("invalid", "\0"));

        // Act
        var failure = catchThrowable(() -> sessions.checkpoint(invalid));

        // Assert
        assertThat(failure).isInstanceOf(Conflict.class);
        assertThat(sessions.run(session.id(), submitted.runId())).isEqualTo(before);
        assertThat(sessions.session(session.id()).nextEventSequence()).isEqualTo(2);
        assertThat(count("session_event")).isEqualTo(1);
        assertThat(count("outbox")).isEqualTo(1);
    }

    @Test
    void compositeReferencesRejectAnotherSessionsRunAndCheckpointEvent() {
        // Arrange
        var submitted = sessions.submit(command(session, UUID.randomUUID(), "b".repeat(64)));
        var other = new Session(UUID.randomUUID(), session.projectId(), session.ownerIssuer(), session.ownerSubject(),
                "Other disposable session", "OPEN", 0, 1);
        sessions.create(other);
        jdbc.update("""
                insert into session_event(session_id,sequence,type,payload_schema_version,payload)
                values (?,2,'FIXTURE_EVENT',1,'{}'::jsonb)
                """, other.id());

        // Act
        var eventFailure = catchThrowable(() -> transactions.executeWithoutResult(status -> jdbc.update("""
                insert into session_event(session_id,sequence,run_id,type,payload_schema_version,payload)
                values (?,1,?,'FIXTURE_EVENT',1,'{}'::jsonb)
                """, other.id(), submitted.runId())));
        var checkpointFailure = catchThrowable(() -> transactions.executeWithoutResult(status -> jdbc.update(
                "update agent_run set checkpoint_sequence=2 where id=?", submitted.runId())));

        // Assert
        assertThat(eventFailure).isInstanceOf(DataAccessException.class);
        assertThat(checkpointFailure).isInstanceOf(DataAccessException.class);
        assertThat(sessions.run(session.id(), submitted.runId()).checkpointSequence()).isEqualTo(1);
        assertThat(sessions.events(other.id(), 0, 100)).singleElement()
                .satisfies(event -> assertThat(event.sequence()).isEqualTo(2));
    }

    @Test
    void sameSessionEventsCannotBeUsedAsAnotherRunsInputOrCheckpoint() {
        // Arrange
        var first = sessions.submit(command(session, UUID.randomUUID(), "b".repeat(64)));
        sessions.checkpoint(checkpoint(first.runId(), 0, RunStatus.SUCCEEDED));
        var second = sessions.submit(command(session, UUID.randomUUID(), "c".repeat(64)));

        // Act
        var checkpointFailure = catchThrowable(() -> transactions.executeWithoutResult(status -> jdbc.update(
                "update agent_run set checkpoint_sequence=3 where id=?", first.runId())));
        var inputFailure = catchThrowable(() -> transactions.executeWithoutResult(status -> jdbc.update("""
                insert into agent_run(id,session_id,profile_revision_id,input_event_sequence,
                                      checkpoint_sequence,status,next_action)
                values (?,?,?,3,3,'SUCCEEDED','FIXTURE_NONE')
                """, UUID.randomUUID(), session.id(), profile.id())));

        // Assert
        assertThat(second.inputEventSequence()).isEqualTo(3);
        assertThat(checkpointFailure).isInstanceOf(DataAccessException.class);
        assertThat(inputFailure).isInstanceOf(DataAccessException.class);
        assertThat(sessions.run(session.id(), first.runId()).checkpointSequence()).isEqualTo(2);
        assertThat(sessions.run(session.id(), second.runId()).checkpointSequence()).isEqualTo(3);
        assertThat(count("agent_run")).isEqualTo(2);
    }

    @Test
    void concurrentCheckpointWritersWaitForSessionLockAndAllocateOrderedSequences() throws Exception {
        // Arrange
        var submitted = sessions.submit(command(session, UUID.randomUUID(), "b".repeat(64)));
        var firstWritten = new CountDownLatch(1);
        var releaseFirst = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            // Act
            var first = executor.submit(() -> transactions.execute(status -> {
                var run = sessions.checkpoint(checkpoint(submitted.runId(), 0, RunStatus.PAUSED));
                firstWritten.countDown();
                await(releaseFirst);
                return run;
            }));
            try {
                await(firstWritten);
                var second = executor.submit(() -> sessions.checkpoint(
                        checkpoint(submitted.runId(), 1, RunStatus.RUNNING)));
                awaitBlockedDatabaseWriter();
                boolean secondFinishedBeforeRelease = second.isDone();
                releaseFirst.countDown();
                var firstResult = first.get(5, TimeUnit.SECONDS);
                var secondResult = second.get(5, TimeUnit.SECONDS);

                // Assert
                assertThat(secondFinishedBeforeRelease).isFalse();
                assertThat(firstResult.version()).isEqualTo(1);
                assertThat(secondResult.version()).isEqualTo(2);
                assertThat(sessions.events(session.id(), 0, 100)).extracting(Event::sequence)
                        .containsExactly(1L, 2L, 3L);
                assertThat(sessions.session(session.id()).nextEventSequence()).isEqualTo(4);
            } finally {
                releaseFirst.countDown();
            }
        }
    }

    @Test
    void duplicateProfileRevisionCannotReplaceItsPinnedContent() {
        // Arrange
        var replacement = new Profile(UUID.randomUUID(), profile.key(), profile.revision(),
                Map.of("endpoint", "changed-fixture"), "f".repeat(64));

        // Act
        var duplicateFailure = catchThrowable(() -> sessions.install(replacement));
        var mutationFailure = catchThrowable(() -> jdbc.update("update model_profile_revision set digest=? where id=?",
                "f".repeat(64), profile.id()));

        // Assert
        assertThat(duplicateFailure).isInstanceOf(Conflict.class);
        assertThat(mutationFailure).isInstanceOf(DataAccessException.class);
        assertThat(count("model_profile_revision")).isEqualTo(1);
    }

    @Test
    void runtimeCannotRewriteSessionRunStepOrOutboxIdentityAndStepAttemptIsUnique() {
        // Arrange
        var submitted = sessions.submit(command(session, UUID.randomUUID(), "b".repeat(64)));
        var replacementProfile = new Profile(UUID.randomUUID(), profile.key(), 2,
                Map.of("endpoint", "second-fixture"), "c".repeat(64));
        sessions.install(replacementProfile);
        var step = UUID.randomUUID();
        insertStep(step, submitted.runId(), 1);

        // Act
        var duplicateFailure = catchThrowable(() -> insertStep(UUID.randomUUID(), submitted.runId(), 1));
        insertStep(UUID.randomUUID(), submitted.runId(), 2);
        var sessionFailure = catchThrowable(() -> jdbc.update("update agent_session set owner_subject='changed-owner' where id=?",
                session.id()));
        var runFailure = catchThrowable(() -> jdbc.update("update agent_run set profile_revision_id=? where id=?",
                replacementProfile.id(), submitted.runId()));
        var stepFailure = catchThrowable(() -> jdbc.update("update run_step set ordinal=2 where id=?", step));
        var outboxFailure = catchThrowable(() -> jdbc.update("update outbox set event_type='REWRITTEN' where run_id=?",
                submitted.runId()));

        // Assert
        assertThat(duplicateFailure).isInstanceOf(DataAccessException.class);
        assertThat(sessionFailure).isInstanceOf(DataAccessException.class);
        assertThat(runFailure).isInstanceOf(DataAccessException.class);
        assertThat(stepFailure).isInstanceOf(DataAccessException.class);
        assertThat(outboxFailure).isInstanceOf(DataAccessException.class);
        assertThat(count("run_step")).isEqualTo(2);
        assertThat(sessions.session(session.id()).ownerSubject()).isEqualTo(session.ownerSubject());
        assertThat(sessions.run(session.id(), submitted.runId()).profileRevisionId()).isEqualTo(profile.id());
        assertThat(jdbc.queryForObject("select ordinal from run_step where id=?", Long.class, step)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select event_type from outbox where run_id=?", String.class,
                submitted.runId())).isEqualTo("USER_INPUT");
    }

    @Test
    void outboxCannotBindAnEventToAnotherRunInTheSameSession() {
        // Arrange
        var first = sessions.submit(command(session, UUID.randomUUID(), "b".repeat(64)));
        sessions.checkpoint(checkpoint(first.runId(), 0, RunStatus.SUCCEEDED));
        var second = sessions.submit(command(session, UUID.randomUUID(), "c".repeat(64)));

        // Act
        var failure = catchThrowable(() -> transactions.executeWithoutResult(status -> jdbc.update("""
                insert into outbox(id,session_id,run_id,event_sequence,event_type,payload,status)
                values (?,?,?,1,'FORGED_EVENT','{}'::jsonb,'PENDING')
                """, UUID.randomUUID(), session.id(), second.runId())));

        // Assert
        assertThat(failure).isInstanceOf(DataAccessException.class);
        assertThat(count("outbox")).isEqualTo(3);
        assertThat(jdbc.queryForList("select event_sequence from outbox order by event_sequence", Long.class))
                .containsExactly(1L, 2L, 3L);
    }

    @Test
    void projectOrOwnerMismatchCannotSubmitIntoTheSession() {
        // Arrange
        var wrongProject = new StartRun(session.id(), UUID.randomUUID(), profile.id(), UUID.randomUUID(),
                session.ownerIssuer(), session.ownerSubject(), UUID.randomUUID(), "b".repeat(64), Map.of());
        var wrongOwner = new StartRun(session.id(), UUID.randomUUID(), profile.id(), session.projectId(),
                session.ownerIssuer(), "different-owner", UUID.randomUUID(), "b".repeat(64), Map.of());

        // Act
        var projectFailure = catchThrowable(() -> sessions.submit(wrongProject));
        var ownerFailure = catchThrowable(() -> sessions.submit(wrongOwner));

        // Assert
        assertThat(projectFailure).isInstanceOf(Conflict.class);
        assertThat(ownerFailure).isInstanceOf(Conflict.class);
        assertThat(count("agent_run")).isZero();
        assertThat(count("command_receipt")).isZero();
    }

    private StartRun command(Session target, UUID key, String digest) {
        return new StartRun(target.id(), UUID.randomUUID(), profile.id(), target.projectId(),
                target.ownerIssuer(), target.ownerSubject(), key, digest, Map.of("message", "fixture input"));
    }

    private Checkpoint checkpoint(UUID runId, long version, RunStatus status) {
        return new Checkpoint(session.id(), runId, version, status, "FIXTURE_NEXT", "FIXTURE_CHECKPOINT",
                Map.of("result", "fixture only"));
    }

    private int count(String table) {
        return jdbc.queryForObject("select count(*) from " + table, Integer.class);
    }

    private void insertStep(UUID id, UUID runId, int attempt) {
        jdbc.update("""
                insert into run_step(id,run_id,ordinal,attempt,kind,status,input_manifest)
                values (?,?,1,?,'INFERENCE','PLANNED','fixture-only-input')
                """, id, runId, attempt);
    }

    private void awaitBlockedDatabaseWriter() throws InterruptedException {
        var deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        do {
            var waiting = jdbc.queryForObject("select count(*) from pg_stat_activity where datname=? "
                    + "and cardinality(pg_blocking_pids(pid)) > 0", Integer.class, database);
            if (waiting != null && waiting > 0) return;
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Second checkpoint writer never waited on the first transaction");
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) throw new AssertionError("Fixture transaction timed out");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Fixture transaction interrupted", interrupted);
        }
    }
}
