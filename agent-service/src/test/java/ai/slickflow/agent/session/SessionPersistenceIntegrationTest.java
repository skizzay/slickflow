package ai.slickflow.agent.session;

import ai.slickflow.agent.AgentDatabaseMigrator;
import ai.slickflow.agent.artifact.adapter.out.JacksonSnapshotCodec;
import ai.slickflow.agent.artifact.adapter.out.JdbcArtifactCatalog;
import ai.slickflow.agent.artifact.adapter.out.JdbcArtifactTransactions;
import ai.slickflow.agent.artifact.adapter.out.LocalArtifactBytes;
import ai.slickflow.agent.artifact.adapter.out.LocalWorkspaceFiles;
import ai.slickflow.agent.artifact.application.ArtifactService;
import ai.slickflow.agent.artifact.domain.ArtifactState;
import ai.slickflow.agent.artifact.domain.ArtifactState.Code;
import ai.slickflow.agent.artifact.domain.ArtifactState.Key;
import ai.slickflow.agent.artifact.domain.ArtifactState.Pin;
import ai.slickflow.agent.artifact.domain.ArtifactState.Snapshot;
import ai.slickflow.agent.artifact.domain.ArtifactState.Workspace;
import ai.slickflow.agent.session.adapter.out.persistence.JdbcAgentStore;
import ai.slickflow.agent.session.adapter.out.persistence.JdbcAgentTransactions;
import ai.slickflow.agent.session.adapter.out.persistence.JdbcTurnStore;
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
import ai.slickflow.agent.session.domain.AgentState.Unavailable;
import ai.slickflow.agent.session.domain.ApiState.Created;
import ai.slickflow.agent.session.domain.ApiDigests;
import ai.slickflow.agent.session.domain.RunControl.Accepted;
import ai.slickflow.agent.session.domain.RunControl.Action;
import ai.slickflow.agent.session.domain.RunControl.Command;
import ai.slickflow.agent.session.domain.RunControl.Request;
import ai.slickflow.agent.session.domain.TurnExecution;
import ai.slickflow.agent.session.domain.TurnExecution.Claim;
import ai.slickflow.agent.session.domain.TurnExecution.Failure;
import ai.slickflow.agent.session.domain.TurnExecution.Intent;
import ai.slickflow.agent.session.domain.TurnExecution.Message;
import ai.slickflow.agent.session.domain.TurnExecution.Output;
import ai.slickflow.agent.session.domain.TurnExecution.Role;
import java.sql.DriverManager;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/** Disposable real PostgreSQL only; no production database or inference provider. */
class SessionPersistenceIntegrationTest {
    private final String abcDigest = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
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
    private JdbcAgentStore store;
    private JdbcTurnStore turns;
    private AgentSessions sessions;
    private Session session;
    private Profile profile;

    @Test
    void contextSnapshotProvenanceIsProjectScopedAndImmutable() {
        // Arrange
        sessions.submit(command(session, UUID.randomUUID(), "b".repeat(64)));
        var snapshot = UUID.randomUUID();
        var artifact = UUID.randomUUID();
        var foreignArtifact = UUID.randomUUID();
        var insertArtifact = "insert into artifact(project_id, id, sha256, size_bytes) values (?, ?, ?, 3)";
        jdbc.update(insertArtifact, session.projectId(), artifact, abcDigest);
        jdbc.update(insertArtifact, UUID.randomUUID(), foreignArtifact, abcDigest);
        var insertSnapshot = """
                insert into context_snapshot(id, project_id, session_id, first_event_sequence, covered_event_sequence,
                    source_manifest, artifact_id, summarizer_profile_revision_id)
                values (?, ?, ?, 1, ?, cast(? as jsonb), ?, ?)
                """;
        var manifest = "{\"sequences\":[1]}";

        // Act
        jdbc.update(insertSnapshot, snapshot, session.projectId(), session.id(), 1, manifest, artifact, profile.id());
        var storedArtifact = jdbc.queryForObject("select artifact_id from context_snapshot where id = ?",
                UUID.class, snapshot);
        var missingEvent = catchThrowable(() -> jdbc.update(insertSnapshot, UUID.randomUUID(), session.projectId(),
                session.id(), Long.MAX_VALUE, manifest, artifact, profile.id()));
        var wrongProject = catchThrowable(() -> jdbc.update(insertSnapshot, UUID.randomUUID(), session.projectId(),
                session.id(), 1, manifest, foreignArtifact, profile.id()));
        var updateDenied = catchThrowable(() ->
                jdbc.update("update context_snapshot set source_manifest = '{}' where id = ?", snapshot));

        // Assert
        assertThat(storedArtifact).isEqualTo(artifact);
        assertThat(missingEvent).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(wrongProject).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(updateDenied).isInstanceOf(DataAccessException.class)
                .hasRootCauseMessage("ERROR: permission denied for table context_snapshot");
    }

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
        store = new JdbcAgentStore(jdbc);
        turns = new JdbcTurnStore(jdbc);
        sessions = new AgentSessionService(store, new JdbcAgentTransactions(manager));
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
    void promotionChecksContentAndProjectBeforeReturningCommittedBytes(@TempDir Path root) throws Exception {
        // Arrange
        var artifacts = artifacts(root);
        var project = session.projectId();
        var id = new Key(project, UUID.randomUUID());
        var bytes = "abc".getBytes(StandardCharsets.UTF_8);

        // Act
        var badDigest = catchThrowable(() -> artifacts.promote(project, id, "0".repeat(64), bytes));
        var invalidBytes = catchThrowable(() -> artifacts.promote(project, id, abcDigest, null));
        var stored = artifacts.promote(project, id, abcDigest, bytes);
        var replay = artifacts.promote(project, id, abcDigest, bytes);
        var foreign = catchThrowable(() -> artifacts.read(UUID.randomUUID(), id));
        var loaded = artifacts.read(project, id);
        var competing = catchThrowable(() -> artifacts.promote(project, id,
                "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", new byte[0]));
        var protectedFromCleanup = artifacts.reap(id);
        Files.writeString(root.resolve(project.toString()).resolve(id.id().toString()), "abd");
        var changed = catchThrowable(() -> artifacts.read(project, id));

        // Assert
        assertArtifactFailure(badDigest, Code.DIGEST_MISMATCH);
        assertArtifactFailure(invalidBytes, Code.INVALID);
        assertArtifactFailure(foreign, Code.NOT_FOUND);
        assertArtifactFailure(competing, Code.CONFLICT);
        assertArtifactFailure(changed, Code.DIGEST_MISMATCH);
        assertThat(replay).isEqualTo(stored);
        assertThat(loaded).containsExactly(bytes);
        assertThat(protectedFromCleanup).isFalse();
        assertThat(count("artifact")).isEqualTo(1);
    }

    @Test
    void rollbackLeavesAnOrphanAndBoundedSweepPreservesThePublishedArtifact(@TempDir Path root) throws Exception {
        // Arrange
        var project = session.projectId();
        var artifacts = artifacts(root);
        var orphan = new Key(project, new UUID(0, 1));
        var live = new Key(project, new UUID(0, 2));
        var staged = new Key(project, new UUID(0, 3));
        var data = "abc".getBytes(StandardCharsets.UTF_8);
        transactions.executeWithoutResult(status -> {
            artifacts.promote(project, orphan, abcDigest, data);
            status.setRollbackOnly();
        });
        artifacts.promote(project, live, abcDigest, data);
        var directory = root.resolve(project.toString());
        Files.writeString(directory.resolve(staged.id() + ".part"), "staging");
        Files.writeString(directory.resolve("foreign-name"), "ignore");

        // Act
        var hidden = catchThrowable(() -> artifacts.read(project, orphan));
        var presentBeforeSweep = Files.exists(directory.resolve(orphan.id().toString()));
        var first = artifacts.sweep(project, null, 1);
        var next = artifacts.sweep(project, first.nextAfter(), 2);
        var end = artifacts.sweep(project, next.nextAfter(), 2);
        var invalid = catchThrowable(() -> artifacts.sweep(project, null, 0));

        // Assert
        assertArtifactFailure(hidden, Code.NOT_FOUND);
        assertArtifactFailure(invalid, Code.INVALID);
        assertThat(presentBeforeSweep).isTrue();
        assertThat(first.nextAfter()).isEqualTo(orphan.id());
        assertThat(first.removed()).isEqualTo(1);
        assertThat(next.examined()).isEqualTo(2);
        assertThat(next.removed()).isEqualTo(1);
        assertThat(end.examined()).isZero();
        assertThat(artifacts.read(project, live)).containsExactly(data);
        assertThat(Files.exists(directory.resolve(orphan.id().toString()))).isFalse();
        assertThat(Files.exists(directory.resolve(staged.id() + ".part"))).isFalse();
        assertThat(Files.exists(directory.resolve("foreign-name"))).isTrue();
    }

    @Test
    void workspaceRecoveryReturnsExactSnapshotAndRejectsForeignChangedOrLostState(@TempDir Path root) throws Exception {
        // Arrange
        var project = session.projectId();
        var artifacts = artifacts(root);
        var run = sessions.submit(command(session, UUID.randomUUID(), "b".repeat(64))).runId();
        var key = new Key(project, UUID.randomUUID());
        var workspace = new Workspace("demo/repo", "a".repeat(40), "main", 2);
        var original = new byte[]{0, 1, -1};
        var snapshot = new Snapshot(workspace, Map.of("src/payload.bin", Base64.getEncoder().encodeToString(original),
                "README.md", "YWJj"));
        var metadata = artifacts.capture(project, key, snapshot);
        var pin = new Pin(run, workspace, key);
        var foreign = new Key(UUID.randomUUID(), UUID.randomUUID());
        artifacts.capture(foreign.projectId(), foreign, snapshot);

        // Act
        var changedIdentity = catchThrowable(() -> artifacts.pin(project,
                new Pin(run, new Workspace("demo/repo", "a".repeat(40), "main", 3), key)));
        var crossProject = catchThrowable(() -> artifacts.pin(foreign.projectId(), new Pin(run, workspace, foreign)));
        artifacts.pin(project, pin);
        artifacts.pin(project, pin);
        var recovered = artifacts(root).restore(project, run);
        artifacts.verifyIfPinned(run);
        var restoredPath = root.resolve("workspaces").resolve(project.toString()).resolve(run.toString());
        var recoveredBytes = Files.readAllBytes(restoredPath.resolve("src/payload.bin"));
        Files.writeString(restoredPath.resolve("README.md"), "changed checkout");
        var changedCheckout = catchThrowable(() -> artifacts.verifyIfPinned(run));
        var refusedOverwrite = catchThrowable(() -> artifacts.restore(project, run));
        var unchangedEdit = Files.readString(restoredPath.resolve("README.md"));
        var hidden = catchThrowable(() -> artifacts.restore(foreign.projectId(), run));
        var differentKey = new Key(project, UUID.randomUUID());
        artifacts.capture(project, differentKey, snapshot);
        var replaced = catchThrowable(() -> artifacts.pin(project, new Pin(run, workspace, differentKey)));
        var path = root.resolve(project.toString()).resolve(key.id().toString());
        Files.delete(path);
        var lost = catchThrowable(() -> artifacts.verifyIfPinned(run));

        // Assert
        assertArtifactFailure(changedIdentity, Code.WORKSPACE_UNVERIFIED);
        assertArtifactFailure(crossProject, Code.NOT_FOUND);
        assertArtifactFailure(hidden, Code.NOT_FOUND);
        assertArtifactFailure(replaced, Code.CONFLICT);
        assertArtifactFailure(lost, Code.WORKSPACE_UNVERIFIED);
        assertArtifactFailure(changedCheckout, Code.WORKSPACE_UNVERIFIED);
        assertArtifactFailure(refusedOverwrite, Code.WORKSPACE_UNVERIFIED);
        assertThat(unchangedEdit).isEqualTo("changed checkout");
        assertThat(recoveredBytes).containsExactly(original);
        assertThat(recovered).isEqualTo(snapshot);
        assertThat(Base64.getDecoder().decode(recovered.files().get("src/payload.bin"))).containsExactly(original);
        assertThat(metadata.key()).isEqualTo(pin.snapshot());
        assertThat(count("run_workspace")).isEqualTo(1);
    }

    @Test
    void cleanupWaitsForPublicationAndKeepsCommittedBytes(@TempDir Path root) throws Exception {
        // Arrange
        var artifacts = artifacts(root);
        var project = session.projectId();
        var key = new Key(project, UUID.randomUUID());
        var bytes = "abc".getBytes(StandardCharsets.UTF_8);
        var promotedBeforeCommit = new CountDownLatch(1);
        var commit = new CountDownLatch(1);
        boolean deleted;

        // Act
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var publisher = workers.submit(() -> transactions.executeWithoutResult(status -> {
                artifacts.promote(project, key, abcDigest, bytes);
                promotedBeforeCommit.countDown();
                await(commit);
            }));
            try {
                await(promotedBeforeCommit);
                var collector = workers.submit(() -> artifacts.reap(key));
                awaitBlockedDatabaseWriter();
                commit.countDown();
                publisher.get(10, TimeUnit.SECONDS);
                deleted = collector.get(10, TimeUnit.SECONDS);
            } finally {
                commit.countDown();
            }
        }

        // Assert
        assertThat(deleted).isFalse();
        assertThat(artifacts.read(project, key)).containsExactly(bytes);
    }

    @Test
    void dispatchReleasesAdmissionWhenAWorkspaceCannotBeVerified() {
        // Arrange
        var run = sessions.submit(command(session, UUID.randomUUID(), "b".repeat(64))).runId();
        var claim = transactions.execute(status -> turns.claim(UUID.randomUUID())).orElseThrow();

        // Act
        transactions.executeWithoutResult(status -> turns.fail(claim, Failure.WORKSPACE_UNVERIFIED));
        var paused = sessions.run(session.id(), run);

        // Assert
        assertThat(paused.status()).isEqualTo(RunStatus.PAUSED);
        assertThat(sessions.events(session.id(), paused.checkpointSequence() - 1, 1).getFirst().payload())
                .containsEntry("reason", "WORKSPACE_UNVERIFIED");
        assertThat(jdbc.queryForObject("select run_id from dispatch_admission", UUID.class)).isNull();
    }

    private ArtifactService artifacts(Path root) {
        return new ArtifactService(new JdbcArtifactCatalog(jdbc), new LocalArtifactBytes(root),
                new JacksonSnapshotCodec(), new LocalWorkspaceFiles(root), new JdbcArtifactTransactions(new JdbcTransactionManager(jdbc.getDataSource())));
    }

    private static void assertArtifactFailure(Throwable cause, Code code) {
        assertThat(cause).isInstanceOfSatisfying(ArtifactState.Failure.class,
                error -> assertThat(error.code()).isEqualTo(code));
    }

    @Test
    void migrationSeedsOneAdmissionSlotAndRuntimeCannotRemoveOrDuplicateIt() {
        // Arrange
        var submitted = sessions.submit(command(session, UUID.randomUUID(), "b".repeat(64)));

        // Act
        var duplicate = catchThrowable(() -> jdbc.update("insert into dispatch_admission default values"));
        var deleted = catchThrowable(() -> jdbc.update("delete from dispatch_admission"));
        var incomplete = catchThrowable(() -> jdbc.update(
                "update dispatch_admission set run_id = ?", submitted.runId()));
        var slots = jdbc.queryForList("select run_id, fence from dispatch_admission");

        // Assert
        assertThat(duplicate).isInstanceOf(DataAccessException.class);
        assertThat(deleted).isInstanceOf(DataAccessException.class);
        assertThat(incomplete).isInstanceOf(DataAccessException.class);
        assertThat(slots).singleElement().satisfies(slot -> {
            assertThat(slot.get("run_id")).isNull();
            assertThat(slot.get("fence")).isEqualTo(0L);
        });
    }

    @Test
    void concurrentDispatchersClaimOneRunAcrossSessionsAndNextClaimUsesNewFence() throws Exception {
        // Arrange
        var another = candidateSession("Separate session");
        sessions.create(another);
        var first = sessions.submit(command(session, UUID.randomUUID(), "b".repeat(64)));
        var second = sessions.submit(command(another, UUID.randomUUID(), "c".repeat(64)));
        var competitorSource = new DriverManagerDataSource(url, runtimeRole, runtimePassword);
        var competitor = new JdbcTurnStore(new JdbcTemplate(competitorSource));
        var competitorTx = new TransactionTemplate(new JdbcTransactionManager(competitorSource));
        var signal = new CountDownLatch(1);

        // Act
        List<Claim> claims;
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var left = threads.submit(() -> {
                await(signal);
                return transactions.execute(status -> turns.claim(UUID.randomUUID()));
            });
            var right = threads.submit(() -> {
                await(signal);
                return competitorTx.execute(status -> competitor.claim(UUID.randomUUID()));
            });
            signal.countDown();
            claims = List.of(left.get(10, TimeUnit.SECONDS), right.get(10, TimeUnit.SECONDS)).stream()
                    .flatMap(Optional::stream).toList();
        }
        var winner = claims.getFirst();
        transactions.executeWithoutResult(status -> turns.fail(winner, Failure.MODEL_UNAVAILABLE));
        var next = transactions.execute(status -> turns.claim(UUID.randomUUID())).orElseThrow();

        // Assert
        assertThat(claims).singleElement().satisfies(claim -> assertThat(claim.run().id()).isEqualTo(first.runId()));
        assertThat(next.run().id()).isEqualTo(second.runId());
        assertThat(next.fence()).isEqualTo(winner.fence() + 1);
    }

    @Test
    void wrongOwnerFenceOrVersionAndExpiredLeaseCannotCommitAndCapacityIsRetained() {
        // Arrange
        var another = candidateSession("Waiting");
        sessions.create(another);
        var first = sessions.submit(command(session, UUID.randomUUID(), "b".repeat(64)));
        var second = sessions.submit(command(another, UUID.randomUUID(), "c".repeat(64)));
        var claim = transactions.execute(status -> turns.claim(UUID.randomUUID())).orElseThrow();
        var intent = intent(claim);
        transactions.execute(status -> turns.prepare(claim, intent));
        var wrongOwner = new Claim(claim.run(), UUID.randomUUID(), claim.fence(), claim.deadline());
        var wrongFence = new Claim(claim.run(), claim.owner(), claim.fence() + 1, claim.deadline());
        var run = claim.run();
        var stale = new Run(run.id(), run.sessionId(), run.profileRevisionId(), run.inputEventSequence(),
                run.checkpointSequence(), run.status(), run.nextAction(), run.version() - 1);
        var wrongVersion = new Claim(stale, claim.owner(), claim.fence(), claim.deadline());

        // Act
        var ownerRejected = catchThrowable(() -> finish(wrongOwner, intent));
        var fenceRejected = catchThrowable(() -> finish(wrongFence, intent));
        var versionRejected = catchThrowable(() -> finish(wrongVersion, intent));
        var unfenced = catchThrowable(() -> sessions.checkpoint(checkpoint(first.runId(), 1, RunStatus.SUCCEEDED)));
        jdbc.update("update dispatch_admission set lease_expires_at=clock_timestamp() - interval '1 second'");
        var expired = new Claim(claim.run(), claim.owner(), claim.fence(), jdbc.queryForObject(
                "select lease_expires_at from dispatch_admission", OffsetDateTime.class).toInstant());
        var expiredRejected = catchThrowable(() -> finish(expired, intent));
        var replacement = transactions.execute(status -> turns.claim(UUID.randomUUID()));

        // Assert
        assertThat(List.of(ownerRejected, fenceRejected, versionRejected, unfenced, expiredRejected))
                .allMatch(Conflict.class::isInstance);
        assertThat(replacement).isEmpty();
        assertThat(sessions.run(session.id(), first.runId()).status()).isEqualTo(RunStatus.RECONCILING);
        assertThat(sessions.run(another.id(), second.runId()).status()).isEqualTo(RunStatus.QUEUED);
        assertThat(jdbc.queryForObject("select run_id from dispatch_admission", UUID.class)).isEqualTo(first.runId());
        assertThat(jdbc.queryForObject("select status from run_step where run_id=?", String.class, first.runId()))
                .isEqualTo("RECONCILING");
        assertThat(sessions.events(session.id(), 1, 10)).singleElement().satisfies(event ->
                assertThat(event.payload()).containsEntry("reason", "LEASE_EXPIRED"));
    }

    @Test
    void expiryBeforeInferenceRecordsTheRecoveryEvidenceExactlyOnceAcrossInstances() {
        // Arrange
        var submitted = sessions.submit(command(session, UUID.randomUUID(), "b".repeat(64)));
        var original = transactions.execute(status -> turns.claim(UUID.randomUUID())).orElseThrow();
        var lateIntent = intent(original);
        jdbc.update("update dispatch_admission set lease_expires_at=clock_timestamp() - interval '1 second'");
        var restarted = new JdbcTurnStore(jdbc);

        // Act
        var firstPoll = transactions.execute(status -> restarted.claim(UUID.randomUUID()));
        var latePreparation = catchThrowable(() -> transactions.execute(status -> turns.prepare(original, lateIntent)));
        var repeatedPoll = transactions.execute(status -> restarted.claim(UUID.randomUUID()));
        var reloaded = sessions.run(session.id(), submitted.runId());
        var checkpoints = sessions.events(session.id(), 1, 10);

        // Assert
        assertThat(firstPoll).isEmpty();
        assertThat(latePreparation).isInstanceOf(Conflict.class);
        assertThat(repeatedPoll).isEmpty();
        assertThat(reloaded.status()).isEqualTo(RunStatus.PAUSED);
        assertThat(count("run_step")).isZero();
        assertThat(count("outbox")).isEqualTo(2);
        assertThat(jdbc.queryForObject("select run_id from dispatch_admission", UUID.class)).isNull();
        assertThat(checkpoints).singleElement().satisfies(event -> {
            assertThat(event.type()).isEqualTo("RUN_PAUSED");
            assertThat(event.payload()).containsEntry("reason", "LEASE_EXPIRED_BEFORE_INFERENCE");
        });
    }

    @Test
    void preparationRequiresSufficientDatabaseTimeAndAnImmutablePinnedManifest() {
        // Arrange
        sessions.submit(command(session, UUID.randomUUID(), "b".repeat(64)));
        var claim = transactions.execute(status -> turns.claim(UUID.randomUUID())).orElseThrow();
        var intent = intent(claim);
        var wrongPin = new Intent(intent.stepId(), new TurnExecution.Profile(profile.id(), "c".repeat(64), 4096, 64, 500),
                intent.messages(), intent.deadline());

        // Act
        var invalidPin = catchThrowable(() -> transactions.execute(status -> turns.prepare(claim, wrongPin)));
        var prepared = transactions.execute(status -> turns.prepare(claim, intent));
        var rewritten = catchThrowable(() -> jdbc.update("update run_step set input_manifest='replacement'"));
        jdbc.update("update dispatch_admission set lease_expires_at=clock_timestamp() + interval '20 seconds'");
        var nearlyExpired = new Claim(claim.run(), claim.owner(), claim.fence(), jdbc.queryForObject(
                "select lease_expires_at from dispatch_admission", OffsetDateTime.class).toInstant());
        var slowIntent = new Intent(UUID.randomUUID(),
                new TurnExecution.Profile(profile.id(), profile.digest(), 4096, 64, 30000),
                intent.messages(), nearlyExpired.deadline());
        var enoughTime = transactions.execute(status -> turns.prepare(nearlyExpired, slowIntent));

        // Assert
        assertThat(invalidPin).isInstanceOf(Conflict.class);
        assertThat(prepared).isTrue();
        assertThat(rewritten).isInstanceOf(DataAccessException.class);
        assertThat(enoughTime).isFalse();
        assertThat(count("run_step")).isEqualTo(1);
    }

    @Test
    void rollbackKeepsAdmissionAndDiscardsAssistantOutputAndOutboxTogether() {
        // Arrange
        var run = sessions.submit(command(session, UUID.randomUUID(), "b".repeat(64)));
        var claim = transactions.execute(status -> turns.claim(UUID.randomUUID())).orElseThrow();
        var intent = intent(claim);
        transactions.execute(status -> turns.prepare(claim, intent));

        // Act
        transactions.executeWithoutResult(status -> {
            turns.succeed(claim, intent, new Output("result", 8, 2, false));
            status.setRollbackOnly();
        });

        var statusAfterRollback = sessions.run(session.id(), run.runId()).status();
        var eventCount = count("session_event");
        var outboxCount = count("outbox");
        expireLease();
        var restarted = new JdbcTurnStore(jdbc);
        var replacement = transactions.execute(status -> restarted.claim(UUID.randomUUID()));

        // Assert
        assertThat(statusAfterRollback).isEqualTo(RunStatus.RUNNING);
        assertThat(eventCount).isEqualTo(1);
        assertThat(outboxCount).isEqualTo(1);
        assertThat(replacement).isEmpty();
        assertThat(sessions.run(session.id(), run.runId()).status()).isEqualTo(RunStatus.RECONCILING);
        assertThat(jdbc.queryForObject("select run_id from dispatch_admission", UUID.class)).isEqualTo(run.runId());
        assertThat(jdbc.queryForObject("select status from run_step", String.class)).isEqualTo("RECONCILING");
        assertThat(sessions.events(session.id(), 0, 10)).extracting(Event::type)
                .containsExactly("USER_INPUT", "RUN_RECONCILING");
        assertThat(count("outbox")).isEqualTo(2);
    }

    @Test
    void resultWithoutItsPreparedStepRollsBackCheckpointAndRetainsAdmission() {
        // Arrange
        var submitted = sessions.submit(command(session, UUID.randomUUID(), "b".repeat(64)));
        var claim = transactions.execute(status -> turns.claim(UUID.randomUUID())).orElseThrow();
        var unprepared = intent(claim);

        // Act
        var failure = catchThrowable(() -> finish(claim, unprepared));

        // Assert
        assertThat(failure).isInstanceOf(Conflict.class);
        assertThat(sessions.run(session.id(), submitted.runId()).status()).isEqualTo(RunStatus.RUNNING);
        assertThat(jdbc.queryForObject("select run_id from dispatch_admission", UUID.class)).isEqualTo(submitted.runId());
        assertThat(count("session_event")).isEqualTo(1);
        assertThat(count("outbox")).isEqualTo(1);
    }

    @Test
    void structuredInputPreservesFieldsInDeterministicOrder() {
        // Arrange
        var runId = UUID.randomUUID();
        sessions.submit(new StartRun(session.id(), runId, profile.id(), session.projectId(), session.ownerIssuer(),
                session.ownerSubject(), UUID.randomUUID(), "b".repeat(64), Map.of("message", "prompt", "context", "details")));
        var claim = transactions.execute(status -> turns.claim(UUID.randomUUID())).orElseThrow();

        // Act
        var context = transactions.execute(status -> turns.context(claim));

        // Assert
        assertThat(context.input()).isEqualTo("{\"context\":\"details\",\"message\":\"prompt\"}");
        assertThat(context.recentNewestFirst()).isEmpty();
    }

    @Test
    void recoveredTurnResumesWithItsCommittedInputFreshFenceAndOriginalBudget() {
        // Arrange
        var submitted = sessions.submit(command(session, UUID.randomUUID(), "b".repeat(64)));
        var first = transactions.execute(status -> turns.claim(UUID.randomUUID())).orElseThrow();
        var deadline = jdbc.queryForObject("select execution_deadline from agent_run", OffsetDateTime.class);
        expireLease();
        transactions.execute(status -> new JdbcTurnStore(jdbc).claim(UUID.randomUUID()));

        // Act
        var paused = sessions.run(session.id(), submitted.runId());
        var resumed = control(submitted.runId(), paused.version(), Action.RESUME, null);
        var second = transactions.execute(status -> turns.claim(UUID.randomUUID())).orElseThrow();
        var rebuilt = transactions.execute(status -> turns.context(second));
        var intent = intent(second);
        transactions.execute(status -> turns.prepare(second, intent));
        finish(second, intent);
        var afterCommit = transactions.execute(status -> new JdbcTurnStore(jdbc).claim(UUID.randomUUID()));
        var lateCancel = catchThrowable(() -> control(submitted.runId(),
                sessions.run(session.id(), submitted.runId()).version(), Action.CANCEL, null));

        // Assert
        assertThat(resumed.status()).isEqualTo(RunStatus.QUEUED);
        assertThat(second.run().id()).isEqualTo(first.run().id());
        assertThat(second.fence()).isGreaterThan(first.fence());
        assertThat(rebuilt.input()).isEqualTo("fixture input");
        assertThat(jdbc.queryForObject("select execution_deadline from agent_run", OffsetDateTime.class)).isEqualTo(deadline);
        assertThat(jdbc.queryForObject("select dispatch_attempts from agent_run", Integer.class)).isEqualTo(2);
        assertThat(afterCommit).isEmpty();
        assertThat(lateCancel).isInstanceOf(Conflict.class);
        assertThat(sessions.events(session.id(), 0, 10)).extracting(Event::type)
                .containsExactly("USER_INPUT", "RUN_PAUSED", "RUN_RESUMED", "ASSISTANT_OUTPUT");
    }

    @Test
    void repeatedPreInferenceCrashesDoNotResetTheClaimBudget() {
        // Arrange
        var submitted = sessions.submit(command(session, UUID.randomUUID(), "b".repeat(64)));
        for (int attempt = 0; attempt < 2; attempt++) {
            var restarted = new JdbcTurnStore(jdbc);
            transactions.execute(status -> restarted.claim(UUID.randomUUID())).orElseThrow();
            expireLease();
            transactions.execute(status -> restarted.claim(UUID.randomUUID()));
            control(submitted.runId(), sessions.run(session.id(), submitted.runId()).version(), Action.RESUME, null);
        }

        // Act
        var rejected = transactions.execute(status -> new JdbcTurnStore(jdbc).claim(UUID.randomUUID()));
        var run = sessions.run(session.id(), submitted.runId());

        // Assert
        assertThat(rejected).isEmpty();
        assertThat(run.status()).isEqualTo(RunStatus.FAILED);
        assertThat(sessions.events(session.id(), run.checkpointSequence() - 1, 1).getFirst().payload())
                .containsEntry("reason", "CLAIM_BUDGET");
        assertThat(count("run_step")).isZero();
    }

    @Test
    void pauseThenCancelWinsBeforeProviderCompletion() {
        // Arrange
        var submitted = sessions.submit(command(session, UUID.randomUUID(), "b".repeat(64)));
        var claim = transactions.execute(status -> turns.claim(UUID.randomUUID())).orElseThrow();
        var intent = intent(claim);
        transactions.execute(status -> turns.prepare(claim, intent));

        // Act
        var paused = control(submitted.runId(), claim.run().version(), Action.PAUSE, null);
        var cancelled = control(submitted.runId(), paused.version(), Action.CANCEL, null);
        finish(claim, intent);

        // Assert
        assertThat(paused.status()).isEqualTo(RunStatus.PAUSING);
        assertThat(cancelled.status()).isEqualTo(RunStatus.CANCELLING);
        assertThat(sessions.run(session.id(), submitted.runId()).status()).isEqualTo(RunStatus.CANCELLED);
        assertThat(sessions.events(session.id(), 0, 10)).extracting(Event::type)
                .containsExactly("USER_INPUT", "RUN_PAUSE_REQUESTED", "RUN_CANCEL_REQUESTED", "RUN_CANCELLED");
        assertThat(jdbc.queryForObject("select run_id from dispatch_admission", UUID.class)).isNull();
    }

    @Test
    void pauseBeforePreparationSettlesWithoutConsumingAnInferenceStep() {
        // Arrange
        var submitted = sessions.submit(command(session, UUID.randomUUID(), "b".repeat(64)));
        var claim = transactions.execute(status -> turns.claim(UUID.randomUUID())).orElseThrow();
        var intent = intent(claim);

        // Act
        control(submitted.runId(), claim.run().version(), Action.PAUSE, null);
        var prepared = transactions.execute(status -> turns.prepare(claim, intent));
        transactions.executeWithoutResult(status -> turns.fail(claim, Failure.WALL_TIME_BUDGET));

        // Assert
        assertThat(prepared).isFalse();
        assertThat(sessions.run(session.id(), submitted.runId()).status()).isEqualTo(RunStatus.PAUSED);
        assertThat(count("run_step")).isZero();
        assertThat(jdbc.queryForObject("select run_id from dispatch_admission", UUID.class)).isNull();
    }

    @Test
    void cancelAfterUncertainInferenceRecordsIntentWithoutReleasingAdmission() {
        // Arrange
        var submitted = sessions.submit(command(session, UUID.randomUUID(), "b".repeat(64)));
        var claim = transactions.execute(status -> turns.claim(UUID.randomUUID())).orElseThrow();
        transactions.execute(status -> turns.prepare(claim, intent(claim)));
        transactions.executeWithoutResult(status -> turns.fail(claim, Failure.INFERENCE_UNCERTAIN));

        // Act
        var current = sessions.run(session.id(), submitted.runId());
        var accepted = control(submitted.runId(), current.version(), Action.CANCEL, null);
        var invalidResume = catchThrowable(() -> control(submitted.runId(), accepted.version(), Action.RESUME, null));
        var extraCancel = catchThrowable(() -> control(submitted.runId(), accepted.version(), Action.CANCEL, null));

        // Assert
        assertThat(accepted.status()).isEqualTo(RunStatus.RECONCILING);
        assertThat(invalidResume).isInstanceOf(Conflict.class);
        assertThat(extraCancel).isInstanceOf(Conflict.class);
        assertThat(sessions.run(session.id(), submitted.runId()).nextAction()).isEqualTo("RECONCILE_CANCEL");
        assertThat(jdbc.queryForObject("select run_id from dispatch_admission", UUID.class)).isEqualTo(submitted.runId());
    }

    @Test
    void modelChangeIsAuditedAndOriginalSubmissionStillReplays() {
        // Arrange
        var original = command(session, UUID.randomUUID(), "a".repeat(64));
        var submitted = sessions.submit(original);
        var alternative = new Profile(UUID.randomUUID(), "alternative", 1, Map.of("endpoint", "fixture"), "b".repeat(64));
        sessions.install(alternative);
        var paused = control(submitted.runId(), 0, Action.PAUSE, null);

        // Act
        var resumed = control(submitted.runId(), paused.version(), Action.RESUME, alternative.id());
        var replay = sessions.submit(original);
        var run = sessions.run(session.id(), submitted.runId());

        // Assert
        assertThat(resumed.status()).isEqualTo(RunStatus.QUEUED);
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.runId()).isEqualTo(run.id());
        assertThat(run.profileRevisionId()).isEqualTo(alternative.id());
        assertThat(sessions.events(session.id(), run.checkpointSequence() - 1, 1).getFirst().payload())
                .containsEntry("previousProfileId", profile.id().toString()).containsEntry("profileId", alternative.id().toString());
    }

    @Test
    void expiredWallBudgetCannotBeReplenishedByPauseAndResume() {
        // Arrange
        var submitted = sessions.submit(command(session, UUID.randomUUID(), "b".repeat(64)));
        transactions.execute(status -> turns.claim(UUID.randomUUID())).orElseThrow();
        expireLease();
        transactions.execute(status -> turns.claim(UUID.randomUUID()));
        var paused = sessions.run(session.id(), submitted.runId());
        jdbc.update("update agent_run set execution_deadline=clock_timestamp() - interval '1 second'");
        control(submitted.runId(), paused.version(), Action.RESUME, null);

        // Act
        var retried = transactions.execute(status -> new JdbcTurnStore(jdbc).claim(UUID.randomUUID()));
        var failed = sessions.run(session.id(), submitted.runId());

        // Assert
        assertThat(retried).isEmpty();
        assertThat(failed.status()).isEqualTo(RunStatus.FAILED);
        assertThat(sessions.events(session.id(), failed.checkpointSequence() - 1, 1).getFirst().payload())
                .containsEntry("reason", "WALL_TIME_BUDGET");
    }

    @Test
    void expiredCancellationWithoutAnIntentSettlesAndFreesCapacity() {
        // Arrange
        var submitted = sessions.submit(command(session, UUID.randomUUID(), "b".repeat(64)));
        var claim = transactions.execute(status -> turns.claim(UUID.randomUUID())).orElseThrow();
        var accepted = control(submitted.runId(), claim.run().version(), Action.CANCEL, null);
        expireLease();

        // Act
        var dispatch = transactions.execute(status -> new JdbcTurnStore(jdbc).claim(UUID.randomUUID()));
        var cancelled = sessions.run(session.id(), submitted.runId());

        // Assert
        assertThat(accepted.status()).isEqualTo(RunStatus.CANCELLING);
        assertThat(dispatch).isEmpty();
        assertThat(cancelled.status()).isEqualTo(RunStatus.CANCELLED);
        assertThat(jdbc.queryForObject("select run_id from dispatch_admission", UUID.class)).isNull();
        assertThat(sessions.events(session.id(), cancelled.checkpointSequence() - 1, 1).getFirst().payload())
                .containsEntry("reason", "LEASE_EXPIRED_BEFORE_INFERENCE");
    }

    @Test
    void knownFailureAfterCancellationSettlesWithoutCommittingOutput() {
        // Arrange
        var submitted = sessions.submit(command(session, UUID.randomUUID(), "b".repeat(64)));
        var claim = transactions.execute(status -> turns.claim(UUID.randomUUID())).orElseThrow();
        transactions.execute(status -> turns.prepare(claim, intent(claim)));
        control(submitted.runId(), claim.run().version(), Action.CANCEL, null);

        // Act
        transactions.executeWithoutResult(status -> turns.fail(claim, Failure.INVALID_OUTPUT));
        var run = sessions.run(session.id(), submitted.runId());

        // Assert
        assertThat(run.status()).isEqualTo(RunStatus.CANCELLED);
        assertThat(jdbc.queryForObject("select status from run_step", String.class)).isEqualTo("CANCELLED");
        assertThat(sessions.events(session.id(), 0, 10)).extracting(Event::type)
                .containsExactly("USER_INPUT", "RUN_CANCEL_REQUESTED", "RUN_CANCELLED");
    }

    @ParameterizedTest
    @EnumSource(value = Action.class, names = {"PAUSE", "CANCEL"})
    void expiryAfterIntentRetainsPendingControlAndRejectsReplacement(Action action) {
        // Arrange
        var submitted = sessions.submit(command(session, UUID.randomUUID(), "b".repeat(64)));
        var claim = transactions.execute(status -> turns.claim(UUID.randomUUID())).orElseThrow();
        transactions.execute(status -> turns.prepare(claim, intent(claim)));
        control(submitted.runId(), claim.run().version(), action, null);
        expireLease();

        // Act
        var replacement = transactions.execute(status -> new JdbcTurnStore(jdbc).claim(UUID.randomUUID()));
        var run = sessions.run(session.id(), submitted.runId());

        // Assert
        assertThat(replacement).isEmpty();
        assertThat(run.status()).isEqualTo(RunStatus.RECONCILING);
        assertThat(run.nextAction()).isEqualTo("RECONCILE_" + action.name());
        assertThat(jdbc.queryForObject("select run_id from dispatch_admission", UUID.class)).isEqualTo(submitted.runId());
    }

    private void expireLease() {
        jdbc.update("update dispatch_admission set lease_expires_at=clock_timestamp() - interval '1 second'");
    }

    private Accepted control(UUID runId, long version, Action action, UUID profileId) {
        var request = new Request(runId, action, profileId, UUID.randomUUID(), version);
        return transactions.execute(status -> turns.control(new Command(request, session.id(), session.projectId(),
                session.ownerIssuer(), session.ownerSubject(), ApiDigests.control(request))));
    }

    private Intent intent(Claim claim) {
        return new Intent(UUID.randomUUID(), new TurnExecution.Profile(profile.id(), profile.digest(), 4096, 64, 500),
                List.of(new Message(Role.USER, "fixture input")), claim.deadline());
    }

    private void finish(Claim claim, Intent intent) {
        transactions.executeWithoutResult(status -> turns.succeed(claim, intent, new Output("result", 8, 2, false)));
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

    @Test
    void duplicateSessionCreationWaitsForTheReceiptWinnerAndCreatesNoOrphanSession() throws Exception {
        // Arrange
        var firstCandidate = candidateSession("Idempotent fixture");
        var secondCandidate = candidateSession("Idempotent fixture");
        var key = UUID.randomUUID();
        var firstWritten = new CountDownLatch(1);
        var releaseFirst = new CountDownLatch(1);
        Created firstResult;
        Created secondResult;
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> transactions.execute(status -> {
                var created = store.createWithReceipt(firstCandidate, key, "b".repeat(64));
                firstWritten.countDown();
                await(releaseFirst);
                return created;
            }));
            try {
                firstWritten.await(5, TimeUnit.SECONDS);

                // Act
                var second = executor.submit(() -> createWithReceipt(secondCandidate, key, "b".repeat(64)));
                awaitBlockedDatabaseWriter();
                releaseFirst.countDown();
                firstResult = first.get(5, TimeUnit.SECONDS);
                secondResult = second.get(5, TimeUnit.SECONDS);
            } finally {
                releaseFirst.countDown();
            }
        }

        // Assert
        assertThat(firstResult).isEqualTo(new Created(firstCandidate.id(), 0));
        assertThat(secondResult).isEqualTo(firstResult);
        assertThat(count("agent_session")).isEqualTo(2);
        assertThat(count("command_receipt")).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from agent_session where id=?", Integer.class,
                secondCandidate.id())).isZero();
    }

    @Test
    void sessionCreationConflictingContentDoesNotCreateAnotherSessionOrReceipt() {
        // Arrange
        var candidate = candidateSession("Original fixture");
        var key = UUID.randomUUID();
        createWithReceipt(candidate, key, "b".repeat(64));
        var conflicting = candidateSession("Changed fixture");

        // Act
        var failure = catchThrowable(() -> createWithReceipt(conflicting, key, "c".repeat(64)));

        // Assert
        assertThat(failure).isInstanceOf(Conflict.class);
        assertThat(count("agent_session")).isEqualTo(2);
        assertThat(count("command_receipt")).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from agent_session where id=?", Integer.class,
                conflicting.id())).isZero();
    }

    @Test
    void creationReceiptAndSessionRollbackTogetherAndTheSameKeyCanBeRetried() {
        // Arrange
        var candidate = candidateSession("Rolled back fixture");
        var key = UUID.randomUUID();

        // Act
        var failure = catchThrowable(() -> transactions.executeWithoutResult(status -> {
            store.createWithReceipt(candidate, key, "b".repeat(64));
            throw new IllegalStateException("fixture rollback");
        }));
        var rowsAfterRollback = count("agent_session");
        var receiptsAfterRollback = count("command_receipt");
        var retried = createWithReceipt(candidate, key, "b".repeat(64));

        // Assert
        assertThat(failure).isInstanceOf(IllegalStateException.class).hasMessage("fixture rollback");
        assertThat(rowsAfterRollback).isEqualTo(1);
        assertThat(receiptsAfterRollback).isZero();
        assertThat(retried).isEqualTo(new Created(candidate.id(), 0));
        assertThat(count("agent_session")).isEqualTo(2);
        assertThat(count("command_receipt")).isEqualTo(1);
    }

    @Test
    void creationReplayReturnsOriginalVersionAfterTheSessionHasAdvanced() {
        // Arrange
        var candidate = candidateSession("Stable receipt fixture");
        var key = UUID.randomUUID();
        var created = createWithReceipt(candidate, key, "b".repeat(64));
        sessions.submit(command(candidate, UUID.randomUUID(), "c".repeat(64)));
        var duplicate = candidateSession("Stable receipt fixture");

        // Act
        var restarted = new JdbcAgentStore(new JdbcTemplate(new DriverManagerDataSource(url, runtimeRole, runtimePassword)));
        var replayed = transactions.execute(status -> restarted.createWithReceipt(duplicate, key, "b".repeat(64)));
        var current = sessions.session(candidate.id());

        // Assert
        assertThat(current.version()).isEqualTo(1);
        assertThat(replayed).isEqualTo(created).isEqualTo(new Created(candidate.id(), 0));
        assertThat(count("agent_session")).isEqualTo(2);
        assertThat(count("command_receipt")).isEqualTo(2);
    }

    @Test
    void checkedSubmissionReplaysBeforeComparingStaleSessionVersion() {
        // Arrange
        var original = command(session, UUID.randomUUID(), "b".repeat(64));
        var submitted = transactions.execute(status -> store.submit(original, 0));
        sessions.checkpoint(checkpoint(submitted.runId(), 0, RunStatus.RUNNING));
        var staleNewCommand = command(session, UUID.randomUUID(), "c".repeat(64));

        // Act
        var replayed = transactions.execute(status -> store.submit(original, 0));
        var failure = catchThrowable(() -> transactions.execute(status -> store.submit(staleNewCommand, 0)));
        var discoveredReplay = transactions.execute(status -> store.replay(original));

        // Assert
        assertThat(replayed.runId()).isEqualTo(submitted.runId());
        assertThat(replayed.inputEventSequence()).isEqualTo(submitted.inputEventSequence());
        assertThat(replayed.replayed()).isTrue();
        assertThat(failure).isInstanceOf(Conflict.class);
        assertThat(discoveredReplay).contains(replayed);
        assertThat(count("agent_run")).isEqualTo(1);
        assertThat(count("command_receipt")).isEqualTo(1);
        assertThat(count("session_event")).isEqualTo(2);
        assertThat(count("outbox")).isEqualTo(2);
    }

    @Test
    void replayOnlyLookupChecksOwnershipBeforeReturningExistingReceipt() {
        // Arrange
        var original = command(session, UUID.randomUUID(), "b".repeat(64));
        sessions.submit(original);
        var foreign = new StartRun(original.sessionId(), UUID.randomUUID(), original.profileRevisionId(), original.projectId(),
                original.callerIssuer(), "foreign-subject", original.idempotencyKey(), original.requestDigest(), original.input());

        // Act
        var failure = catchThrowable(() -> transactions.execute(status -> store.replay(foreign)));

        // Assert
        assertThat(failure).isInstanceOf(Conflict.class);
        assertThat(count("command_receipt")).isEqualTo(1);
    }

    @Test
    void runLookupsReturnOnlyTheCurrentNonterminalRunAndDoNotInventMissingResources() {
        // Arrange
        var submitted = sessions.submit(command(session, UUID.randomUUID(), "b".repeat(64)));

        // Act
        var found = transactions.execute(status -> store.findRun(submitted.runId()));
        var current = transactions.execute(status -> store.currentRun(session.id()));
        var missing = transactions.execute(status -> store.findRun(UUID.randomUUID()));
        sessions.checkpoint(checkpoint(submitted.runId(), 0, RunStatus.SUCCEEDED));
        var terminal = transactions.execute(status -> store.currentRun(session.id()));

        // Assert
        assertThat(found).isPresent();
        assertThat(found.orElseThrow().sessionId()).isEqualTo(session.id());
        assertThat(current).contains(submitted.runId());
        assertThat(missing).isEmpty();
        assertThat(terminal).isEmpty();
    }

    @Test
    void sessionViewReadsVersionAndCurrentRunFromOneSnapshot() {
        // Arrange
        var command = command(session, UUID.randomUUID(), "b".repeat(64));

        // Act
        var empty = transactions.execute(status -> store.view(session.id()));
        var submitted = sessions.submit(command);
        var active = transactions.execute(status -> store.view(session.id()));
        sessions.checkpoint(checkpoint(submitted.runId(), 0, RunStatus.SUCCEEDED));
        var terminal = transactions.execute(status -> store.view(session.id()));
        var missingFailure = catchThrowable(() -> transactions.execute(status -> store.view(UUID.randomUUID())));

        // Assert
        assertThat(empty.session().version()).isZero();
        assertThat(empty.currentRunId()).isNull();
        assertThat(active.session().version()).isEqualTo(1);
        assertThat(active.currentRunId()).isEqualTo(submitted.runId());
        assertThat(terminal.session().version()).isEqualTo(2);
        assertThat(terminal.currentRunId()).isNull();
        assertThat(missingFailure).isInstanceOf(Conflict.class);
    }

    @Test
    void malformedStoredCreationReceiptCannotReturnAnotherOwnersSession() {
        // Arrange
        var foreign = new Session(UUID.randomUUID(), session.projectId(), session.ownerIssuer(), "foreign-owner",
                "Foreign fixture", "OPEN", 0, 1);
        sessions.create(foreign);
        var key = UUID.randomUUID();
        jdbc.update("""
                insert into command_receipt(caller_issuer,caller_subject,project_id,operation,idempotency_key,
                    request_digest,session_id,run_id,response_status)
                values (?,?,?,'CREATE_SESSION',?,?,?,null,201)
                """, session.ownerIssuer(), session.ownerSubject(), session.projectId(), key, "b".repeat(64), foreign.id());
        var candidate = candidateSession("Invalid receipt fixture");

        // Act
        var failure = catchThrowable(() -> createWithReceipt(candidate, key, "b".repeat(64)));

        // Assert
        assertThat(failure).isInstanceOf(Unavailable.class);
        assertThat(count("agent_session")).isEqualTo(2);
        assertThat(count("command_receipt")).isEqualTo(1);
    }

    @Test
    void malformedStoredRunReceiptFailsUnavailableInsteadOfDereferencingNull() {
        // Arrange
        var key = UUID.randomUUID();
        jdbc.update("""
                insert into command_receipt(caller_issuer,caller_subject,project_id,operation,idempotency_key,
                    request_digest,session_id,run_id,response_status)
                values (?,?,?,'START_RUN',?,?,?,null,202)
                """, session.ownerIssuer(), session.ownerSubject(), session.projectId(), key, "b".repeat(64), session.id());
        var command = command(session, key, "b".repeat(64));

        // Act
        var failure = catchThrowable(() -> transactions.execute(status -> store.replay(command)));

        // Assert
        assertThat(failure).isInstanceOf(Unavailable.class);
        assertThat(count("agent_run")).isZero();
        assertThat(count("session_event")).isZero();
    }

    private Session candidateSession(String title) {
        return new Session(UUID.randomUUID(), session.projectId(), session.ownerIssuer(), session.ownerSubject(), title, "OPEN", 0, 1);
    }

    private Created createWithReceipt(Session candidate, UUID key, String digest) {
        return transactions.execute(status -> store.createWithReceipt(candidate, key, digest));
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
