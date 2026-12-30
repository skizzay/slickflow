package ai.slickflow.agent.session.adapter.in.http;

import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

/** Real HTTP/JWT/PostgreSQL verification; synthetic model metadata never establishes live qualification. */
class AgentApiIntegrationTest extends AgentApiFixture {
    @Test
    void authenticatedCreationAndReadsExposeOwnedVersionsAndResourceLocations() throws Exception {
        // Arrange
        var body = createBody(project, "synthetic owned session");
        var key = UUID.randomUUID();

        // Act
        var created = send("POST", "/sessions", ownerToken, body, key, null);
        var id = UUID.fromString(tree(created).path("id").stringValue());
        var loaded = send("GET", "/sessions/" + id, ownerToken, null, null, null);

        // Assert
        assertThat(created.statusCode()).isEqualTo(201);
        assertThat(created.headers().firstValue("Location")).contains("/api/agent/v1/sessions/" + id);
        assertThat(created.headers().firstValue("ETag")).contains("\"0\"");
        assertThat(tree(created).path("version").longValue()).isZero();
        assertThat(loaded.statusCode()).isEqualTo(200);
        assertThat(tree(loaded).path("projectId").stringValue()).isEqualTo(project.toString());
        assertThat(tree(loaded).path("title").stringValue()).isEqualTo("synthetic owned session");
        assertThat(tree(loaded).path("status").stringValue()).isEqualTo("OPEN");
        assertThat(tree(loaded).path("nextEventSequence").longValue()).isEqualTo(1);
        assertThat(loaded.headers().firstValue("ETag")).contains("\"0\"");
        assertThat(created.headers().allValues("Set-Cookie")).isEmpty();
    }

    @Test
    void jwtSignatureIssuerAudienceExpiryAndRequiredSubjectFailClosed() throws Exception {
        // Arrange
        var otherKey = new RSAKeyGenerator(2048).keyID("isolated-fixture").generate();
        var expiry = Instant.now().plusSeconds(300);
        var invalid = List.of(
                token(otherKey, ISSUER, AUDIENCE, "owner-a", SCOPES, expiry),
                token(key, "https://other-issuer.example.invalid", AUDIENCE, "owner-a", SCOPES, expiry),
                token(key, ISSUER, "other-audience", "owner-a", SCOPES, expiry),
                token(key, ISSUER, AUDIENCE, "owner-a", SCOPES, Instant.now().minusSeconds(300)),
                token(key, ISSUER, AUDIENCE, "owner-a", SCOPES, null),
                token(key, ISSUER, AUDIENCE, null, SCOPES, expiry));
        var responses = new ArrayList<HttpResponse<String>>();

        // Act
        for (var credential : invalid) responses.add(send("GET", "/model-profiles?projectId=" + project, credential, null, null, null));

        // Assert
        assertThat(responses).allSatisfy(response -> {
            assertThat(response.statusCode()).isEqualTo(401);
            assertThat(tree(response).path("code").stringValue()).isNotBlank();
            assertThat(tree(response).path("requestId").stringValue()).isNotBlank();
            assertThat(response.body()).doesNotContain("private", "SignedJWT", "RSASSA");
        });
        assertThat(count("agent_session")).isZero();
    }

    @Test
    void absentCredentialsUnknownSubjectsAndInsufficientScopesCannotUseTheApi() throws Exception {
        // Arrange
        var unknown = token(key, ISSUER, AUDIENCE, "unknown-subject", SCOPES, Instant.now().plusSeconds(300));
        var noScope = token(key, ISSUER, AUDIENCE, "owner-a", "other.scope", Instant.now().plusSeconds(300));

        // Act
        var absent = send("GET", "/model-profiles?projectId=" + project, null, null, null, null);
        var ungranted = send("GET", "/model-profiles?projectId=" + project, unknown, null, null, null);
        var insufficient = send("GET", "/model-profiles?projectId=" + project, noScope, null, null, null);

        // Assert
        assertThat(absent.statusCode()).isEqualTo(401);
        assertThat(ungranted.statusCode()).isEqualTo(403);
        assertThat(insufficient.statusCode()).isEqualTo(403);
        assertThat(PROFILE_LOOKUPS.get()).isZero();
    }

    @Test
    void workerAndReadOnlyServiceCredentialsCannotAcquireSessionWriteAuthority() throws Exception {
        // Arrange
        var body = createBody(project, "must not be created");

        // Act
        var worker = send("POST", "/sessions", workerToken, body, UUID.randomUUID(), null);
        var reader = send("POST", "/sessions", readerToken, body, UUID.randomUUID(), null);

        // Assert
        assertThat(worker.statusCode()).isEqualTo(403);
        assertThat(reader.statusCode()).isEqualTo(403);
        assertThat(count("agent_session")).isZero();
        assertThat(count("command_receipt")).isZero();
    }

    @Test
    void servicesOwnTheirSessionsWithoutImpersonatingTheUser() throws Exception {
        // Arrange
        var sessionId = createdSession(serviceToken, project);

        // Act
        var own = send("GET", "/sessions/" + sessionId, serviceToken, null, null, null);
        var otherOwner = send("GET", "/sessions/" + sessionId, ownerToken, null, null, null);
        var owner = admin.queryForObject("select owner_subject from agent.agent_session where id=?", String.class, sessionId);

        // Assert
        assertThat(own.statusCode()).isEqualTo(200);
        assertThat(otherOwner.statusCode()).isEqualTo(404);
        assertThat(owner).isEqualTo("service-a");
    }

    @Test
    void anotherProjectCannotReadOrSubmitToAnOwnedSessionOrRun() throws Exception {
        // Arrange
        var sessionId = createdSession(ownerToken, project);
        var submitted = send("POST", "/sessions/" + sessionId + "/runs", ownerToken, runBody("fixture"), UUID.randomUUID(), "\"0\"");
        var runId = UUID.fromString(tree(submitted).path("runId").stringValue());

        // Act
        var session = send("GET", "/sessions/" + sessionId, foreignToken, null, null, null);
        var run = send("GET", "/runs/" + runId, foreignToken, null, null, null);
        var mutation = send("POST", "/sessions/" + sessionId + "/runs", foreignToken, runBody("forbidden"), UUID.randomUUID(), "\"1\"");
        var projectMutation = send("POST", "/sessions", ownerToken, createBody(otherProject, "forbidden"), UUID.randomUUID(), null);

        // Assert
        assertThat(session.statusCode()).isEqualTo(404);
        assertThat(run.statusCode()).isEqualTo(404);
        assertThat(mutation.statusCode()).isEqualTo(404);
        assertThat(projectMutation.statusCode()).isEqualTo(403);
        assertThat(count("agent_run")).isEqualTo(1);
    }

    @Test
    void ownerFieldsAndDuplicateJsonKeysCannotSpoofIdentityOrChangeTheCanonicalCommand() throws Exception {
        // Arrange
        var spoofed = "{\"projectId\":\"" + project + "\",\"title\":\"fixture\",\"ownerSubject\":\"service-a\"}";
        var duplicate = "{\"projectId\":\"" + project + "\",\"title\":\"first\",\"title\":\"second\"}";

        // Act
        var spoofResponse = send("POST", "/sessions", ownerToken, spoofed, UUID.randomUUID(), null);
        var duplicateResponse = send("POST", "/sessions", ownerToken, duplicate, UUID.randomUUID(), null);

        // Assert
        assertThat(spoofResponse.statusCode()).isEqualTo(400);
        assertThat(duplicateResponse.statusCode()).isEqualTo(400);
        assertThat(count("agent_session")).isZero();
    }

    @Test
    void oversizedAndNonJsonBodiesAreRejectedBeforePersistence() throws Exception {
        // Arrange
        var large = createBody(project, "x".repeat(70000));
        var nonJson = HttpRequest.newBuilder(URI.create(base + "/api/agent/v1/sessions"))
                .header("Authorization", "Bearer " + ownerToken).header("Idempotency-Key", UUID.randomUUID().toString())
                .header("Content-Type", "text/plain").POST(HttpRequest.BodyPublishers.ofString("fixture")).build();

        // Act
        var oversized = send("POST", "/sessions", ownerToken, large, UUID.randomUUID(), null);
        var media = http.send(nonJson, HttpResponse.BodyHandlers.ofString());

        // Assert
        assertThat(oversized.statusCode()).isEqualTo(413);
        assertThat(media.statusCode()).isEqualTo(415);
        assertThat(count("agent_session")).isZero();
        assertThat(oversized.body()).doesNotContain("x".repeat(100));
    }

    @Test
    void creationRequiresACanonicalIdempotencyKeyAndRejectsConflictingReuse() throws Exception {
        // Arrange
        var body = createBody(project, "first title");
        var key = UUID.randomUUID();
        var badKey = HttpRequest.newBuilder(URI.create(base + "/api/agent/v1/sessions"))
                .header("Authorization", "Bearer " + ownerToken).header("Idempotency-Key", "1-1-1-1-1")
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build();

        // Act
        var absent = send("POST", "/sessions", ownerToken, body, null, null);
        var malformed = http.send(badKey, HttpResponse.BodyHandlers.ofString());
        var first = send("POST", "/sessions", ownerToken, body, key, null);
        var retry = send("POST", "/sessions", ownerToken, body, key, null);
        var conflict = send("POST", "/sessions", ownerToken, createBody(project, "changed title"), key, null);

        // Assert
        assertThat(absent.statusCode()).isEqualTo(400);
        assertThat(malformed.statusCode()).isEqualTo(400);
        assertThat(first.statusCode()).isEqualTo(201);
        assertThat(retry.statusCode()).isEqualTo(201);
        assertThat(tree(retry)).isEqualTo(tree(first));
        assertThat(conflict.statusCode()).isEqualTo(409);
        assertThat(count("agent_session")).isEqualTo(1);
        assertThat(count("command_receipt")).isEqualTo(1);
    }

    @Test
    void concurrentCreationRetriesCommitOneSessionAndOneReceipt() throws Exception {
        // Arrange
        var body = createBody(project, "same concurrent command");
        var key = UUID.randomUUID();
        var request = request("POST", "/sessions", ownerToken, body, key, null);

        // Act
        var first = http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        var second = http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        var firstResult = first.get();
        var secondResult = second.get();

        // Assert
        assertThat(firstResult.statusCode()).isEqualTo(201);
        assertThat(secondResult.statusCode()).isEqualTo(201);
        assertThat(tree(secondResult)).isEqualTo(tree(firstResult));
        assertThat(count("agent_session")).isEqualTo(1);
        assertThat(count("command_receipt")).isEqualTo(1);
    }

    @Test
    void runSubmissionPinsTheProfileAndCommitsInputReceiptAndOutboxTogether() throws Exception {
        // Arrange
        var sessionId = createdSession(ownerToken, project);

        // Act
        var submitted = send("POST", "/sessions/" + sessionId + "/runs", ownerToken, runBody("synthetic task"), UUID.randomUUID(), "\"0\"");
        var runId = UUID.fromString(tree(submitted).path("runId").stringValue());
        var run = send("GET", "/runs/" + runId, ownerToken, null, null, null);
        var session = send("GET", "/sessions/" + sessionId, ownerToken, null, null, null);

        // Assert
        assertThat(submitted.statusCode()).isEqualTo(202);
        assertThat(submitted.headers().firstValue("Location")).contains("/api/agent/v1/runs/" + runId);
        assertThat(submitted.headers().firstValue("ETag")).contains("\"0\"");
        assertThat(run.statusCode()).isEqualTo(200);
        assertThat(tree(run).path("profileRevisionId").stringValue()).isEqualTo(PROFILE.id().toString());
        assertThat(tree(run).path("status").stringValue()).isEqualTo("QUEUED");
        assertThat(tree(run).path("inputEventSequence").longValue()).isEqualTo(1);
        assertThat(tree(session).path("version").longValue()).isEqualTo(1);
        assertThat(tree(session).path("currentRunId").stringValue()).isEqualTo(runId.toString());
        assertThat(count("agent_run")).isEqualTo(1);
        assertThat(count("session_event")).isEqualTo(1);
        assertThat(count("outbox")).isEqualTo(1);
        assertThat(count("command_receipt")).isEqualTo(2);
    }

    @Test
    void replayReturnsOriginalRunBeforeAvailabilityOrVersionChecksWithoutRepeatingWork() throws Exception {
        // Arrange
        var sessionId = createdSession(ownerToken, project);
        var key = UUID.randomUUID();
        var body = runBody("same task");
        var first = send("POST", "/sessions/" + sessionId + "/runs", ownerToken, body, key, "\"0\"");
        PROFILE_AVAILABLE.set(false);
        PROFILE_LOOKUPS.set(0);

        // Act
        var replay = send("POST", "/sessions/" + sessionId + "/runs", ownerToken, body, key, "\"0\"");
        var conflict = send("POST", "/sessions/" + sessionId + "/runs", ownerToken, runBody("changed task"), key, "\"0\"");

        // Assert
        assertThat(first.statusCode()).isEqualTo(202);
        assertThat(replay.statusCode()).isEqualTo(202);
        assertThat(tree(replay)).isEqualTo(tree(first));
        assertThat(conflict.statusCode()).isEqualTo(409);
        assertThat(PROFILE_LOOKUPS.get()).isZero();
        assertThat(count("agent_run")).isEqualTo(1);
        assertThat(count("session_event")).isEqualTo(1);
        assertThat(count("outbox")).isEqualTo(1);
    }

    @Test
    void missingMalformedAndStaleSessionPreconditionsNeverSubmitAnotherRun() throws Exception {
        // Arrange
        var sessionId = createdSession(ownerToken, project);
        var body = runBody("fixture task");

        // Act
        var missing = send("POST", "/sessions/" + sessionId + "/runs", ownerToken, body, UUID.randomUUID(), null);
        var malformed = send("POST", "/sessions/" + sessionId + "/runs", ownerToken, body, UUID.randomUUID(), "*");
        var stale = send("POST", "/sessions/" + sessionId + "/runs", ownerToken, body, UUID.randomUUID(), "\"1\"");
        var first = send("POST", "/sessions/" + sessionId + "/runs", ownerToken, body, UUID.randomUUID(), "\"0\"");
        var activeConflict = send("POST", "/sessions/" + sessionId + "/runs", ownerToken, body, UUID.randomUUID(), "\"1\"");

        // Assert
        assertThat(missing.statusCode()).isEqualTo(428);
        assertThat(malformed.statusCode()).isEqualTo(400);
        assertThat(stale.statusCode()).isEqualTo(409);
        assertThat(first.statusCode()).isEqualTo(202);
        assertThat(activeConflict.statusCode()).isEqualTo(409);
        assertThat(count("agent_run")).isEqualTo(1);
        assertThat(count("session_event")).isEqualTo(1);
    }

    @Test
    void concurrentRunRetriesCommitOneInputAndReturnOneRunIdentity() throws Exception {
        // Arrange
        var sessionId = createdSession(ownerToken, project);
        var request = request("POST", "/sessions/" + sessionId + "/runs", ownerToken, runBody("same task"), UUID.randomUUID(), "\"0\"");

        // Act
        var first = http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        var second = http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        var firstResult = first.get();
        var secondResult = second.get();

        // Assert
        assertThat(firstResult.statusCode()).isEqualTo(202);
        assertThat(secondResult.statusCode()).isEqualTo(202);
        assertThat(tree(secondResult)).isEqualTo(tree(firstResult));
        assertThat(count("agent_run")).isEqualTo(1);
        assertThat(count("session_event")).isEqualTo(1);
        assertThat(count("outbox")).isEqualTo(1);
    }

    @Test
    void databaseFailureRollsBackCreationReceiptAndDoesNotLeakSqlOrConsumeTheKey() throws Exception {
        // Arrange
        var key = UUID.randomUUID();
        var body = createBody(project, "rollback fixture");
        admin.execute("create function agent.reject_fixture_session() returns trigger language plpgsql as $$ begin raise exception 'private-fixture-sql-detail'; end; $$");
        admin.execute("create trigger fixture_failure before insert on agent.agent_session for each row execute function agent.reject_fixture_session()");

        // Act
        var failure = send("POST", "/sessions", ownerToken, body, key, null);
        int sessionsAfterFailure = count("agent_session");
        int receiptsAfterFailure = count("command_receipt");
        admin.execute("drop trigger fixture_failure on agent.agent_session");
        var retry = send("POST", "/sessions", ownerToken, body, key, null);

        // Assert
        assertThat(failure.statusCode()).isEqualTo(503);
        assertThat(tree(failure).path("requestId").stringValue()).isNotBlank();
        assertThat(failure.body()).doesNotContain("private-fixture-sql-detail", "Jdbc", "SQL", "insert into");
        assertThat(sessionsAfterFailure).isZero();
        assertThat(receiptsAfterFailure).isZero();
        assertThat(retry.statusCode()).isEqualTo(201);
        assertThat(count("agent_session")).isEqualTo(1);
    }

    @Test
    void concurrentResumeRetriesReturnTheSameReceiptAndCancellationStaysTerminal() throws Exception {
        // Arrange
        var path = "/runs/" + queuedRun();
        var pause = send("POST", path + "/pause", ownerToken, "{}", UUID.randomUUID(), "\"0\"");
        var key = UUID.randomUUID();
        var request = request("POST", path + "/resume", ownerToken, "{}", key, "\"1\"");

        // Act
        var first = http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        var second = http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        var resumed = first.get();
        var replay = second.get();
        var differentRequest = send("POST", path + "/resume", ownerToken,
                "{\"profileId\":\"" + PROFILE.id() + "\"}", key, "\"1\"");
        var cancelled = send("POST", path + "/cancel", ownerToken, "{}", UUID.randomUUID(), "\"2\"");
        var refused = send("POST", path + "/resume", ownerToken, "{}", UUID.randomUUID(), "\"3\"");

        // Assert
        assertThat(pause.statusCode()).isEqualTo(202);
        assertThat(tree(pause).path("status").stringValue()).isEqualTo("PAUSED");
        assertThat(resumed.statusCode()).isEqualTo(202);
        assertThat(resumed.headers().firstValue("ETag")).contains("\"2\"");
        assertThat(tree(resumed).path("status").stringValue()).isEqualTo("QUEUED");
        assertThat(replay.statusCode()).isEqualTo(202);
        assertThat(tree(replay)).isEqualTo(tree(resumed));
        assertThat(differentRequest.statusCode()).isEqualTo(409);
        assertThat(cancelled.statusCode()).isEqualTo(202);
        assertThat(tree(cancelled).path("status").stringValue()).isEqualTo("CANCELLED");
        assertThat(refused.statusCode()).isEqualTo(409);
        assertThat(count("session_event")).isEqualTo(4);
        assertThat(count("command_receipt")).isEqualTo(5);
    }

    @Test
    void controlRechecksCurrentOwnershipVersionAndProfileAvailability() throws Exception {
        // Arrange
        var path = "/runs/" + queuedRun();
        var pause = send("POST", path + "/pause", ownerToken, "{}", UUID.randomUUID(), "\"0\"");
        PROFILE_AVAILABLE.set(false);

        // Act
        var foreign = send("POST", path + "/cancel", foreignToken, "{}", UUID.randomUUID(), "\"1\"");
        var missingVersion = send("POST", path + "/resume", ownerToken, "{}", UUID.randomUUID(), null);
        var invalidBody = send("POST", path + "/resume", ownerToken, "{\"extra\":1}", UUID.randomUUID(), "\"1\"");
        var pinnedOnCancel = send("POST", path + "/cancel", ownerToken,
                "{\"profileId\":\"" + PROFILE.id() + "\"}", UUID.randomUUID(), "\"1\"");
        var stale = send("POST", path + "/resume", ownerToken, "{}", UUID.randomUUID(), "\"0\"");
        var ungranted = send("POST", path + "/resume", ownerToken,
                "{\"profileId\":\"" + UUID.randomUUID() + "\"}", UUID.randomUUID(), "\"1\"");
        var unavailable = send("POST", path + "/resume", ownerToken, "{}", UUID.randomUUID(), "\"1\"");

        // Assert
        assertThat(pause.statusCode()).isEqualTo(202);
        assertThat(foreign.statusCode()).isEqualTo(404);
        assertThat(missingVersion.statusCode()).isEqualTo(428);
        assertThat(invalidBody.statusCode()).isEqualTo(400);
        assertThat(pinnedOnCancel.statusCode()).isEqualTo(400);
        assertThat(stale.statusCode()).isEqualTo(409);
        assertThat(ungranted.statusCode()).isEqualTo(403);
        assertThat(unavailable.statusCode()).isEqualTo(503);
        assertThat(count("session_event")).isEqualTo(2);
    }

    private UUID queuedRun() throws Exception {
        var sessionId = createdSession(ownerToken, project);
        var submitted = send("POST", "/sessions/" + sessionId + "/runs", ownerToken,
                runBody("recoverable fixture"), UUID.randomUUID(), "\"0\"");
        return UUID.fromString(tree(submitted).path("runId").stringValue());
    }

    @Test
    void restartPreservesOwnedReadbackAndOriginalCreationAndSubmissionReceipts() throws Exception {
        // Arrange
        var creationKey = UUID.randomUUID();
        var creationBody = createBody(project, "restart fixture");
        var created = send("POST", "/sessions", ownerToken, creationBody, creationKey, null);
        var sessionId = UUID.fromString(tree(created).path("id").stringValue());
        var runKey = UUID.randomUUID();
        var input = runBody("persisted task");
        var submitted = send("POST", "/sessions/" + sessionId + "/runs", ownerToken, input, runKey, "\"0\"");
        var runId = UUID.fromString(tree(submitted).path("runId").stringValue());
        context.close();
        context = null;

        // Act
        startApi();
        var session = send("GET", "/sessions/" + sessionId, ownerToken, null, null, null);
        var run = send("GET", "/runs/" + runId, ownerToken, null, null, null);
        var creationReplay = send("POST", "/sessions", ownerToken, creationBody, creationKey, null);
        var submissionReplay = send("POST", "/sessions/" + sessionId + "/runs", ownerToken, input, runKey, "\"0\"");

        // Assert
        assertThat(session.statusCode()).isEqualTo(200);
        assertThat(tree(session).path("version").longValue()).isEqualTo(1);
        assertThat(run.statusCode()).isEqualTo(200);
        assertThat(tree(run).path("profileRevisionId").stringValue()).isEqualTo(PROFILE.id().toString());
        assertThat(tree(creationReplay)).isEqualTo(tree(created));
        assertThat(tree(submissionReplay)).isEqualTo(tree(submitted));
        assertThat(creationReplay.headers().firstValue("ETag")).contains("\"0\"");
        assertThat(count("agent_session")).isEqualTo(1);
        assertThat(count("agent_run")).isEqualTo(1);
    }

    @Test
    void profileListingUsesProjectAndScopeAuthorizationWithoutExposingInternalRoutingOrSecrets() throws Exception {
        // Arrange
        var missingScope = token(key, ISSUER, AUDIENCE, "owner-a", "agent.sessions.read", Instant.now().plusSeconds(300));

        // Act
        var allowed = send("GET", "/model-profiles?projectId=" + project, ownerToken, null, null, null);
        var projectDenied = send("GET", "/model-profiles?projectId=" + otherProject, ownerToken, null, null, null);
        var scopeDenied = send("GET", "/model-profiles?projectId=" + project, missingScope, null, null, null);

        // Assert
        assertThat(allowed.statusCode()).isEqualTo(200);
        assertThat(tree(allowed).path("profiles").size()).isEqualTo(1);
        assertThat(tree(allowed).path("profiles").get(0).path("id").stringValue()).isEqualTo(PROFILE.id().toString());
        assertThat(allowed.body()).doesNotContain("endpoint", "secretReference", "ggufSha256", "llamaBuild");
        assertThat(projectDenied.statusCode()).isEqualTo(403);
        assertThat(scopeDenied.statusCode()).isEqualTo(403);
    }

    @Test
    void realJdbcPersistenceRunsOffReactiveEventLoopThreads() throws Exception {
        // Arrange
        JDBC_THREADS.clear();

        // Act
        var created = send("POST", "/sessions", ownerToken, createBody(project, "thread fixture"), UUID.randomUUID(), null);
        var sessionId = UUID.fromString(tree(created).path("id").stringValue());
        var loaded = send("GET", "/sessions/" + sessionId, ownerToken, null, null, null);
        var submitted = send("POST", "/sessions/" + sessionId + "/runs", ownerToken, runBody("thread task"), UUID.randomUUID(), "\"0\"");
        var threads = List.copyOf(JDBC_THREADS);

        // Assert
        assertThat(created.statusCode()).isEqualTo(201);
        assertThat(loaded.statusCode()).isEqualTo(200);
        assertThat(submitted.statusCode()).isEqualTo(202);
        assertThat(threads).isNotEmpty().allSatisfy(name -> assertThat(name).doesNotStartWith("reactor-http"));
        assertThat(threads).anySatisfy(name -> assertThat(name).contains("boundedElastic"));
    }
}
