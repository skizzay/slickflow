package ai.slickflow.agent.config;

import ai.slickflow.agent.AgentApplication;
import ai.slickflow.agent.AgentDatabaseMigrator;
import ai.slickflow.agent.model.ModelFixtures;
import ai.slickflow.agent.model.application.DisabledModels;
import ai.slickflow.agent.model.application.ModelService;
import ai.slickflow.agent.model.application.port.in.Models;
import ai.slickflow.agent.model.domain.DeploymentManifest;
import ai.slickflow.agent.model.domain.ModelDigests;
import ai.slickflow.agent.model.domain.ModelFailure;
import ai.slickflow.agent.model.domain.ModelFailure.Code;
import ai.slickflow.agent.model.domain.ModelProfile;
import ai.slickflow.agent.session.application.port.in.AgentSessions;
import ai.slickflow.agent.session.domain.AgentState.RunStatus;
import ai.slickflow.agent.session.domain.AgentState.Session;
import ai.slickflow.agent.session.domain.AgentState.StartRun;
import com.sun.net.httpserver.HttpServer;
import com.zaxxer.hikari.HikariDataSource;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.DriverManager;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/** Unique disposable PostgreSQL databases/roles only; no H2 or skipped integration fallback. */
class AgentBootstrapIntegrationTest {
    private static final String FIXTURE_PASSWORD = "isolated-fixture-only";
    private String adminUrl;
    private String database;
    private String migrationRole;
    private String runtimeRole;
    private String url;
    private JdbcTemplate admin;
    private DriverManagerDataSource owner;
    private DriverManagerDataSource runtime;

    @BeforeEach
    void fixture() throws Exception {
        adminUrl = System.getenv("SLICKFLOW_DB_URL");
        assertThat(adminUrl).as("Use the disposable agent verification entry point").isNotBlank();
        String suffix = UUID.randomUUID().toString().replace("-", "");
        database = "agent_boot_" + suffix;
        migrationRole = "agent_owner_" + suffix;
        runtimeRole = "agent_runtime_" + suffix;
        try (var connection = DriverManager.getConnection(adminUrl, System.getenv("SLICKFLOW_DB_USER"), System.getenv("SLICKFLOW_DB_PASSWORD"));
             var statement = connection.createStatement()) {
            statement.execute("create role " + migrationRole + " login password '" + FIXTURE_PASSWORD + "'");
            statement.execute("create role " + runtimeRole + " login password '" + FIXTURE_PASSWORD + "'");
            statement.execute("create database " + database + " owner " + migrationRole);
        }
        url = adminUrl.substring(0, adminUrl.lastIndexOf('/') + 1) + database + "?currentSchema=agent";
        owner = new DriverManagerDataSource(url, migrationRole, FIXTURE_PASSWORD);
        runtime = new DriverManagerDataSource(url, runtimeRole, FIXTURE_PASSWORD);
        admin = new JdbcTemplate(new DriverManagerDataSource(url, System.getenv("SLICKFLOW_DB_USER"), System.getenv("SLICKFLOW_DB_PASSWORD")));
        admin.execute("create schema slickflow");
        admin.execute("create table slickflow.sentinel(value text)");
        admin.update("insert into slickflow.sentinel values ('untouched-fixture')");
        admin.execute("create schema flowable");
        admin.execute("create table flowable.sentinel(value text)");
    }

    @AfterEach
    void cleanup() throws Exception {
        if (database == null) return;
        try (var connection = DriverManager.getConnection(adminUrl, System.getenv("SLICKFLOW_DB_USER"), System.getenv("SLICKFLOW_DB_PASSWORD"));
             var statement = connection.createStatement()) {
            statement.execute("drop database if exists " + database + " with (force)");
            statement.execute("drop role if exists " + runtimeRole);
            statement.execute("drop role if exists " + migrationRole);
        }
    }

    private void migrate() { AgentDatabaseMigrator.migrate(owner, url, runtimeRole); }

    private ConfigurableApplicationContext start(String role, boolean http, String... extra) {
        var arguments = new ArrayList<>(List.of("--slickflow.agent.database.url=" + url,
                "--slickflow.agent.database.username=" + role,
                "--slickflow.agent.database.password=" + FIXTURE_PASSWORD,
                "--logging.level.root=ERROR"));
        arguments.addAll(List.of(extra));
        if (http) arguments.add("--server.port=0");
        return new SpringApplicationBuilder(AgentApplication.class)
                .web(http ? WebApplicationType.REACTIVE : WebApplicationType.NONE)
                .run(arguments.toArray(String[]::new));
    }


    @Test
    void migrationAndRestrictedRuntimePreserveOtherSchemasAndHistoryAcrossRestart() {
        // Arrange
        migrate();

        // Act
        migrate();
        var first = runtimeSnapshot();
        var restarted = runtimeSnapshot();
        var tableCount = admin.queryForObject("select count(*) from information_schema.tables where table_schema='agent'", Integer.class);
        var migrationCount = admin.queryForObject("select count(*) from agent.flyway_schema_history where version='1' and success", Integer.class);
        var sentinel = admin.queryForObject("select value from slickflow.sentinel", String.class);

        // Assert
        assertThat(first).containsEntry("poolSize", 4).containsEntry("schema", "agent")
                .containsEntry("flywayEnabled", "false").containsEntry("address", "127.0.0.1")
                .containsEntry("port", "8081").containsEntry("exposedEndpoints", "health")
                .containsEntry("runCount", 0).containsEntry("modelsDisabled", true);
        assertThat(restarted).isEqualTo(first);
        assertThat(tableCount).isEqualTo(10);
        assertThat(migrationCount).isEqualTo(1);
        assertThat(sentinel).isEqualTo("untouched-fixture");
    }

    @Test
    void artifactMetadataUsesProjectIdentityAndIsInsertOnlyForRuntime() {
        // Arrange
        migrate();
        var jdbc = new JdbcTemplate(runtime);
        var artifact = UUID.randomUUID();
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();
        String insert = "insert into artifact(project_id,id,sha256,size_bytes) values (?,?,?,?)";
        String digest = "a".repeat(64);

        // Act
        jdbc.update(insert, first, artifact, digest, 17L);
        jdbc.update(insert, second, artifact, "b".repeat(64), 9L);
        var duplicate = catchThrowable(() -> jdbc.update(insert, first, artifact, digest, 17L));
        var badDigest = catchThrowable(() -> jdbc.update(insert, first, UUID.randomUUID(), "../fixture", 0L));
        var negativeSize = catchThrowable(() -> jdbc.update(insert, first, UUID.randomUUID(), digest, -1L));
        var update = catchThrowable(() -> jdbc.update("update artifact set size_bytes=0"));
        var delete = catchThrowable(() -> jdbc.update("delete from artifact"));

        // Assert
        assertThat(jdbc.queryForObject("select sha256 from artifact where project_id=? and id=?",
                String.class, first, artifact)).isEqualTo(digest);
        assertThat(jdbc.queryForObject("select size_bytes from artifact where project_id=? and id=?",
                Long.class, second, artifact)).isEqualTo(9L);
        assertThat(duplicate).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(badDigest).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(negativeSize).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(update).isInstanceOf(DataAccessException.class);
        assertThat(delete).isInstanceOf(DataAccessException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"select count(*) from slickflow.sentinel", "create table agent.forbidden(id integer)",
            "delete from agent_session", "update session_event set type='REWRITTEN'",
            "update model_profile_revision set profile_key='REWRITTEN'",
            "update command_receipt set operation='REWRITTEN'", "update flyway_schema_history set checksum=0"})
    void runtimeRejectsAccessOutsideItsTablePrivileges(String sql) {
        // Arrange
        migrate();
        var jdbc = new JdbcTemplate(runtime);

        // Act
        var failure = catchThrowable(() -> jdbc.execute(sql));

        // Assert
        assertThat(failure).isInstanceOf(RuntimeException.class);
    }

    @Test
    void runtimeRefusesMissingSchemaWithoutCreatingObjects() {
        // Arrange: the fixture database has no agent schema.

        // Act
        var failure = catchThrowable(() -> start(runtimeRole, false));

        // Assert
        assertThat(failure).isInstanceOf(RuntimeException.class);
        assertThat(admin.queryForObject("select count(*) from pg_namespace where nspname='agent'", Integer.class)).isZero();
    }

    @Test
    void runtimeRefusesMigrationOwner() {
        // Arrange
        migrate();

        // Act
        var failure = catchThrowable(() -> start(migrationRole, false));

        // Assert
        assertThat(failure).isInstanceOf(RuntimeException.class);
    }

    @Test
    void runtimeRejectsModifiedMigrationHistoryWithoutRepair() {
        // Arrange
        migrate();
        admin.update("update agent.flyway_schema_history set checksum=0 where version='1'");

        // Act
        var failure = catchThrowable(() -> start(runtimeRole, false));

        // Assert
        assertThat(failure).isInstanceOf(RuntimeException.class);
        assertThat(admin.queryForObject("select checksum from agent.flyway_schema_history where version='1'", Integer.class)).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"IMMUTABLE_UPDATE", "PUBLIC_DELETE", "CONTROL_SCHEMA_USAGE", "PUBLIC_CREATE",
            "GLOBAL_READ_MEMBERSHIP", "OWNER_MEMBERSHIP"})
    void runtimeRejectsEffectiveExcessPrivileges(String grant) {
        // Arrange
        migrate();
        admin.execute(excessPrivilege(grant));
        var schema = new AgentDatabaseSchema("agent");

        // Act
        var failure = catchThrowable(() -> AgentDatabasePrivileges.validateRuntime(runtime, schema));

        // Assert
        assertThat(failure).isInstanceOf(IllegalStateException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"CONTROL_SCHEMA_USAGE", "OWNER_MEMBERSHIP"})
    void migrationRejectsExistingCrossSchemaOrOwnerPrivileges(String grant) {
        // Arrange
        migrate();
        admin.execute(excessPrivilege(grant));

        // Act
        var failure = catchThrowable(this::migrate);

        // Assert
        assertThat(failure).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void temporaryTableCannotSpoofTheDeferredUserInputConstraint() {
        // Arrange
        migrate();
        UUID sessionId = UUID.randomUUID();
        UUID profileId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        admin.update("insert into agent.agent_session(id,project_id,owner_issuer,owner_subject,title) values (?,?,?,?,?)",
                sessionId, UUID.randomUUID(), "fixture", "fixture", "isolated");
        admin.update("insert into agent.model_profile_revision(id,profile_key,revision,configuration,digest) values (?, 'fixture',1,'{}',?)",
                profileId, "a".repeat(64));
        var jdbc = new JdbcTemplate(runtime);
        var transaction = new TransactionTemplate(new JdbcTransactionManager(runtime));

        // Act
        var failure = catchThrowable(() -> transaction.executeWithoutResult(status -> {
            jdbc.execute("create temporary table session_event(session_id uuid, sequence bigint, run_id uuid, type text)");
            jdbc.execute("set local search_path to pg_temp, agent");
            jdbc.update("""
                    insert into agent.agent_run(id,session_id,profile_revision_id,input_event_sequence,checkpoint_sequence,status,next_action)
                    values (?,?,?,1,1,'QUEUED','PREPARE_CONTEXT')
                    """, runId, sessionId, profileId);
            jdbc.update("""
                    insert into agent.session_event(session_id,sequence,run_id,type,payload_schema_version,payload)
                    values (?,1,?,'SYSTEM',1,'{}')
                    """, sessionId, runId);
            jdbc.update("insert into pg_temp.session_event values (?,1,?,'USER_INPUT')", sessionId, runId);
        }));

        // Assert
        assertThat(failure).isInstanceOf(RuntimeException.class);
        assertThat(admin.queryForObject("select count(*) from agent.agent_run", Integer.class)).isZero();
        assertThat(admin.queryForObject("select count(*) from agent.session_event", Integer.class)).isZero();
    }

    @Test
    void onlyHealthIsPublicAndDatabaseFailureChangesHealthToUnavailable() throws Exception {
        // Arrange
        migrate();
        try (var context = start(runtimeRole, true)) {
            int port = ((WebServerApplicationContext) context).getWebServer().getPort();
            var client = HttpClient.newHttpClient();
            String base = "http://127.0.0.1:" + port;

            // Act
            var health = client.send(HttpRequest.newBuilder(URI.create(base + "/actuator/health")).build(), HttpResponse.BodyHandlers.ofString());
            var denied = client.send(HttpRequest.newBuilder(URI.create(base + "/api/agent/v1/sessions")).build(), HttpResponse.BodyHandlers.ofString());
            try (var connection = DriverManager.getConnection(adminUrl, System.getenv("SLICKFLOW_DB_USER"), System.getenv("SLICKFLOW_DB_PASSWORD"));
                 var statement = connection.createStatement()) {
                statement.execute("drop database " + database + " with (force)");
            }
            var unavailable = client.send(HttpRequest.newBuilder(URI.create(base + "/actuator/health"))
                    .timeout(Duration.ofSeconds(15)).build(), HttpResponse.BodyHandlers.ofString());

            // Assert
            assertThat(health.statusCode()).isEqualTo(200);
            assertThat(health.body()).isEqualTo("{\"status\":\"UP\"}");
            assertThat(denied.statusCode()).isEqualTo(401);
            assertThat(unavailable.statusCode()).isEqualTo(503);
            assertThat(unavailable.body()).isEqualTo("{\"status\":\"DOWN\"}");
        }
    }

    @Test
    void explicitlyEnabledRegistryImportsWithoutQualifyingOrCallingInference() throws Exception {
        // Arrange
        migrate();
        var path = Path.of(getClass().getResource("/model/trusted-registry-fixture.yaml").toURI()).toString();

        // Act
        try (var context = start(runtimeRole, false, "--slickflow.agent.models.enabled=true",
                "--slickflow.agent.models.registry-path=" + path)) {
            var models = context.getBean(Models.class);
            var failure = catchThrowable(() -> models.resolve(UUID.fromString("00000000-0000-0000-0000-000000000183")));
            var imported = admin.queryForObject("select count(*) from agent.model_profile_revision", Integer.class);

            // Assert
            assertThat(models).isInstanceOf(ModelService.class);
            assertThat(imported).isEqualTo(1);
            assertThat(failure).isInstanceOf(ModelFailure.class);
            assertThat(((ModelFailure) failure).code())
                    .isEqualTo(Code.UNQUALIFIED);
        }
    }

    @Test
    void invalidRuntimePrivilegesBlockRegistryWritesBeforeImportInitialization() throws Exception {
        // Arrange
        migrate();
        admin.execute("grant update on agent.model_profile_revision to " + runtimeRole);
        var path = Path.of(getClass().getResource("/model/trusted-registry-fixture.yaml").toURI()).toString();

        // Act
        var failure = catchThrowable(() -> start(runtimeRole, false, "--slickflow.agent.models.enabled=true",
                "--slickflow.agent.models.registry-path=" + path));

        // Assert
        assertThat(failure).isInstanceOf(RuntimeException.class);
        assertThat(admin.queryForObject("select count(*) from agent.model_profile_revision", Integer.class)).isZero();
    }

    @Test
    void enablingApiWithoutAnIdentityContractFailsClosed() {
        // Arrange
        migrate();

        // Act
        var failure = catchThrowable(() -> start(runtimeRole, true, "--slickflow.agent.api.enabled=true"));

        // Assert
        assertThat(failure).isInstanceOf(RuntimeException.class);
        assertThat(admin.queryForObject("select count(*) from agent.agent_session", Integer.class)).isZero();
    }

    @Test
    void dispatchPollsThroughHttpAndPersistsExactTurnAndBoundedHistory(@TempDir Path temp) throws Exception {
        // Arrange
        migrate();
        var profile = ModelFixtures.profile();
        var json = new JsonMapper();
        var calls = new LinkedBlockingQueue<ProviderCall>();
        var endpoint = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        endpoint.createContext("/v1/chat/completions", exchange -> {
            try (exchange) {
                var observed = json.readTree(exchange.getRequestBody().readAllBytes());
                // A separate JDBC connection can see the intent while HTTP is still in flight.
                var manifest = admin.queryForObject("""
                        select input_manifest from agent.run_step where status='RUNNING'
                        """, String.class);
                calls.add(new ProviderCall(observed, json.readTree(manifest)));
                var body = completion("fixture-model", "stop").getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        endpoint.start();
        try {
            var settings = modelSettings(temp, profile, endpoint);
            var session = fixtureSession();
            UUID first;
            RunStatus beforeStart;
            try (var context = start(runtimeRole, false, settings)) {
                var sessions = context.getBean(AgentSessions.class);
                sessions.create(session);
                first = submit(sessions, session, profile.id(), "First question");
                beforeStart = sessions.run(session.id(), first).status();
            }

            // Act
            try (var context = start(runtimeRole, false, withDispatch(settings))) {
                var sessions = context.getBean(AgentSessions.class);
                var firstState = awaitStatus(sessions, session, first, RunStatus.SUCCEEDED);
                var second = submit(sessions, session, profile.id(), "Second question");
                var secondState = awaitStatus(sessions, session, second, RunStatus.SUCCEEDED);
                var initial = calls.poll(1, TimeUnit.SECONDS);
                var followup = calls.poll(1, TimeUnit.SECONDS);
                var events = sessions.events(session.id(), 0, 10);

                // Assert
                assertThat(beforeStart).isEqualTo(RunStatus.QUEUED);
                assertThat(firstState).isEqualTo(RunStatus.SUCCEEDED);
                assertThat(secondState).isEqualTo(RunStatus.SUCCEEDED);
                assertThat(initial).isNotNull();
                assertThat(followup).isNotNull();
                assertThat(initial.request().path("messages").size()).isEqualTo(2);
                assertThat(followup.request().path("messages").size()).isEqualTo(4);
                assertThat(followup.request().path("messages").get(1).path("content").stringValue()).isEqualTo("First question");
                assertThat(followup.request().path("messages").get(2).path("role").stringValue()).isEqualTo("assistant");
                assertThat(followup.request().path("messages").get(2).path("content").stringValue()).isEqualTo("Fixture answer");
                for (var call : List.of(initial, followup)) {
                    assertThat(call.request().path("model").stringValue()).isEqualTo("fixture-model");
                    assertThat(call.request().path("max_tokens").intValue()).isEqualTo(64);
                    assertThat(call.request().has("tools")).isFalse();
                    assertThat(call.manifest().path("profile").path("fingerprint").stringValue()).isEqualTo(profile.fingerprint());
                    assertThat(call.manifest().path("stepLimit").intValue()).isEqualTo(1);
                    assertThat(call.manifest().path("deadline").stringValue()).isNotBlank();
                    var intended = call.manifest().path("messages");
                    var sent = call.request().path("messages");
                    assertThat(intended.size()).isEqualTo(sent.size());
                    for (int i = 0; i < intended.size(); i++) {
                        assertThat(intended.get(i).path("role").stringValue()).isEqualToIgnoringCase(sent.get(i).path("role").stringValue());
                        assertThat(intended.get(i).path("content")).isEqualTo(sent.get(i).path("content"));
                    }
                }
                assertThat(events.stream().map(event -> event.type())).containsExactly(
                        "USER_INPUT", "ASSISTANT_OUTPUT", "USER_INPUT", "ASSISTANT_OUTPUT");
                assertThat(events.getLast().payload()).containsEntry("content", "Fixture answer")
                        .containsEntry("promptTokens", "8").containsEntry("completionTokens", "3");
                assertThat(admin.queryForObject("select count(*) from agent.outbox", Integer.class)).isEqualTo(4);
                assertThat(admin.queryForObject("select run_id from agent.dispatch_admission", UUID.class)).isNull();
                assertThat(calls).isEmpty();
            }
        } finally {
            endpoint.stop(0);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"wrong-model", "length", "unavailable"})
    void invalidOrUncertainHttpResultsNeverCommitAResultOrToolIntent(String outcome, @TempDir Path temp) throws Exception {
        // Arrange
        migrate();
        var profile = ModelFixtures.profile();
        var endpoint = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        endpoint.createContext("/v1/chat/completions", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                var body = completion("wrong-model".equals(outcome) ? outcome : "fixture-model",
                        "length".equals(outcome) ? outcome : "stop").getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders("unavailable".equals(outcome) ? 503 : 200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        endpoint.start();
        try (var context = start(runtimeRole, false, withDispatch(modelSettings(temp, profile, endpoint)))) {
            var sessions = context.getBean(AgentSessions.class);
            var session = fixtureSession();
            sessions.create(session);
            boolean uncertain = "unavailable".equals(outcome);
            var expectedState = uncertain ? RunStatus.RECONCILING : RunStatus.FAILED;

            // Act
            var run = submit(sessions, session, profile.id(), "Synthetic question");
            var state = awaitStatus(sessions, session, run, expectedState);
            var events = sessions.events(session.id(), 0, 10);

            // Assert
            assertThat(state).isEqualTo(expectedState);
            assertThat(events.stream().map(event -> event.type())).containsExactly("USER_INPUT",
                    uncertain ? "RUN_RECONCILING" : "RUN_FAILED");
            assertThat(events.getLast().payload()).containsOnlyKeys("reason").containsEntry("reason",
                    switch (outcome) {
                        case "wrong-model" -> "INVALID_OUTPUT";
                        case "length" -> "TOKEN_BUDGET";
                        default -> "INFERENCE_UNCERTAIN";
                    });
            assertThat(admin.queryForObject("select run_id from agent.dispatch_admission", UUID.class))
                    .isEqualTo(uncertain ? run : null);
            assertThat(admin.queryForObject("select kind from agent.run_step", String.class)).isEqualTo("INFERENCE");
        } finally {
            endpoint.stop(0);
        }
    }

    @Test
    void dispatchOptInWithoutModelsFailsClosed() {
        // Arrange
        migrate();

        // Act
        var failure = catchThrowable(() -> start(runtimeRole, false, "--slickflow.agent.dispatch.enabled=true"));

        // Assert
        assertThat(failure).isInstanceOf(RuntimeException.class);
        assertThat(admin.queryForObject("select fence from agent.dispatch_admission", Long.class)).isZero();
    }

    private Session fixtureSession() {
        return new Session(UUID.randomUUID(), UUID.randomUUID(), "fixture-issuer", "fixture-subject", "Test", "OPEN", 0, 1);
    }

    private UUID submit(AgentSessions sessions, Session session, UUID profileId, String message) {
        return sessions.submit(new StartRun(session.id(), UUID.randomUUID(), profileId, session.projectId(),
                session.ownerIssuer(), session.ownerSubject(), UUID.randomUUID(), "a".repeat(64),
                Map.of("message", message))).runId();
    }

    private RunStatus awaitStatus(AgentSessions sessions, Session session, UUID runId, RunStatus expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        RunStatus state;
        do {
            state = sessions.run(session.id(), runId).status();
            if (state == expected || state.terminal() || state == RunStatus.RECONCILING) return state;
            Thread.sleep(25);
        } while (deadline - System.nanoTime() > 0);
        return state;
    }

    private String[] modelSettings(Path temp, ModelProfile profile, HttpServer server) throws Exception {
        String origin = "http://127.0.0.1:" + server.getAddress().getPort();
        var deployment = new DeploymentManifest(profile.id(), profile.fingerprint(), profile.endpointAlias(),
                ModelDigests.sha256(origin), profile.identity(), profile.capabilities(), true, "synthetic-only");
        var registry = Files.writeString(temp.resolve("fixture.json"), new JsonMapper().writeValueAsString(Map.of(
                "endpoints", Map.of(profile.endpointAlias(), origin), "profiles", List.of(profile), "deployments", List.of(deployment))));
        return new String[]{"--slickflow.agent.models.enabled=true", "--slickflow.agent.models.allow-http-loopback=true",
                "--slickflow.agent.models.registry-path=" + registry};
    }

    private String[] withDispatch(String[] settings) {
        var args = new ArrayList<>(List.of(settings));
        args.add("--slickflow.agent.dispatch.enabled=true");
        return args.toArray(String[]::new);
    }

    private static String completion(String model, String finish) {
        return """
                {"model":"%s","choices":[{"finish_reason":"%s","message":{"role":"assistant","content":"Fixture answer"}}],
                 "usage":{"prompt_tokens":8,"completion_tokens":3}}
                """.formatted(model, finish);
    }

    private record ProviderCall(JsonNode request, JsonNode manifest) {}

    private Map<String, Object> runtimeSnapshot() {
        try (var context = start(runtimeRole, false)) {
            var pool = context.getBean(HikariDataSource.class);
            var environment = context.getEnvironment();
            return Map.of("modelsDisabled", context.getBean(Models.class) instanceof DisabledModels,
                    "poolSize", pool.getMaximumPoolSize(), "schema", pool.getSchema(),
                    "flywayEnabled", environment.getProperty("spring.flyway.enabled"),
                    "address", environment.getProperty("server.address"), "port", environment.getProperty("server.port"),
                    "exposedEndpoints", environment.getProperty("management.endpoints.web.exposure.include"),
                    "runCount", context.getBean(JdbcTemplate.class).queryForObject("select count(*) from agent_run", Integer.class));
        }
    }

    private String excessPrivilege(String grant) {
        return switch (grant) {
            case "IMMUTABLE_UPDATE" -> "grant update on agent.model_profile_revision to " + runtimeRole;
            case "PUBLIC_DELETE" -> "grant delete on agent.agent_session to public";
            case "CONTROL_SCHEMA_USAGE" -> "grant usage on schema slickflow to " + runtimeRole;
            case "PUBLIC_CREATE" -> "grant create on schema public to " + runtimeRole;
            case "GLOBAL_READ_MEMBERSHIP" -> "grant pg_read_all_data to " + runtimeRole;
            case "OWNER_MEMBERSHIP" -> "grant " + migrationRole + " to " + runtimeRole;
            default -> throw new IllegalArgumentException("Unknown fixture grant");
        };
    }
}
