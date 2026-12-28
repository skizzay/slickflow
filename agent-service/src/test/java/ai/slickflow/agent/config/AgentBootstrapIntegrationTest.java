package ai.slickflow.agent.config;

import ai.slickflow.agent.AgentApplication;
import ai.slickflow.agent.AgentDatabaseMigrator;
import com.zaxxer.hikari.HikariDataSource;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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

    private ConfigurableApplicationContext start(String role, boolean http) {
        var arguments = new ArrayList<>(List.of("--slickflow.agent.database.url=" + url,
                "--slickflow.agent.database.username=" + role,
                "--slickflow.agent.database.password=" + FIXTURE_PASSWORD,
                "--logging.level.root=ERROR"));
        if (http) arguments.add("--server.port=0");
        return new SpringApplicationBuilder(AgentApplication.class)
                .web(http ? WebApplicationType.REACTIVE : WebApplicationType.NONE)
                .run(arguments.toArray(String[]::new));
    }

    @Test
    void migrationAndRestrictedRuntimePreserveOtherSchemasAndHistoryAcrossRestart() {
        migrate();
        migrate();
        try (var first = start(runtimeRole, false)) {
            var pool = first.getBean(HikariDataSource.class);
            assertThat(pool.getMaximumPoolSize()).isEqualTo(4);
            assertThat(pool.getSchema()).isEqualTo("agent");
            assertThat(admin.queryForObject("select count(*) from information_schema.tables where table_schema='agent'", Integer.class)).isEqualTo(8);
            assertThat(admin.queryForObject("select count(*) from agent.flyway_schema_history where version='1' and success", Integer.class)).isEqualTo(1);
            assertThat(admin.queryForObject("select value from slickflow.sentinel", String.class)).isEqualTo("untouched-fixture");
            assertThat(first.getEnvironment().getProperty("spring.flyway.enabled")).isEqualTo("false");
            assertThat(first.getEnvironment().getProperty("server.address")).isEqualTo("127.0.0.1");
            assertThat(first.getEnvironment().getProperty("server.port")).isEqualTo("8081");
            assertThat(first.getEnvironment().getProperty("management.endpoints.web.exposure.include")).isEqualTo("health");
        }
        try (var restarted = start(runtimeRole, false)) {
            assertThat(restarted.getBean(JdbcTemplate.class).queryForObject("select count(*) from agent_run", Integer.class)).isZero();
        }
        var jdbc = new JdbcTemplate(runtime);
        assertThatThrownBy(() -> jdbc.queryForObject("select count(*) from slickflow.sentinel", Integer.class)).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> jdbc.execute("create table agent.forbidden(id integer)")).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> jdbc.update("delete from agent_session")).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> jdbc.update("update session_event set type='REWRITTEN'")).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> jdbc.update("update model_profile_revision set profile_key='REWRITTEN'")).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> jdbc.update("update command_receipt set operation='REWRITTEN'")).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> jdbc.update("update flyway_schema_history set checksum=0")).isInstanceOf(RuntimeException.class);
    }

    @Test
    void runtimeRefusesMissingSchemaAndMigrationOwnerWithoutCreatingOrRepairingObjects() {
        assertThatThrownBy(() -> start(runtimeRole, false)).isInstanceOf(RuntimeException.class);
        assertThat(admin.queryForObject("select count(*) from pg_namespace where nspname='agent'", Integer.class)).isZero();
        migrate();
        assertThatThrownBy(() -> start(migrationRole, false)).isInstanceOf(RuntimeException.class);
        Integer checksum = admin.queryForObject("select checksum from agent.flyway_schema_history where version='1'", Integer.class);
        admin.update("update agent.flyway_schema_history set checksum=0 where version='1'");
        assertThatThrownBy(() -> start(runtimeRole, false)).isInstanceOf(RuntimeException.class);
        assertThat(admin.queryForObject("select checksum from agent.flyway_schema_history where version='1'", Integer.class)).isZero();
        admin.update("update agent.flyway_schema_history set checksum=? where version='1'", checksum);
    }

    @Test
    void effectiveExcessPublicMembershipAndCrossSchemaPrivilegesFailClosed() {
        migrate();
        var schema = new AgentDatabaseSchema("agent");
        admin.execute("grant update on agent.model_profile_revision to " + runtimeRole);
        assertThatThrownBy(() -> AgentDatabasePrivileges.validateRuntime(runtime, schema)).isInstanceOf(IllegalStateException.class);
        admin.execute("revoke update on agent.model_profile_revision from " + runtimeRole);
        admin.execute("grant delete on agent.agent_session to public");
        assertThatThrownBy(() -> AgentDatabasePrivileges.validateRuntime(runtime, schema)).isInstanceOf(IllegalStateException.class);
        admin.execute("revoke delete on agent.agent_session from public");
        admin.execute("grant usage on schema slickflow to " + runtimeRole);
        assertThatThrownBy(() -> AgentDatabasePrivileges.validateRuntime(runtime, schema)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(this::migrate).isInstanceOf(IllegalStateException.class);
        admin.execute("revoke usage on schema slickflow from " + runtimeRole);
        admin.execute("grant create on schema public to " + runtimeRole);
        assertThatThrownBy(() -> AgentDatabasePrivileges.validateRuntime(runtime, schema)).isInstanceOf(IllegalStateException.class);
        admin.execute("revoke create on schema public from " + runtimeRole);
        admin.execute("grant pg_read_all_data to " + runtimeRole);
        assertThatThrownBy(() -> AgentDatabasePrivileges.validateRuntime(runtime, schema)).isInstanceOf(IllegalStateException.class);
        admin.execute("revoke pg_read_all_data from " + runtimeRole);
        admin.execute("grant " + migrationRole + " to " + runtimeRole);
        assertThatThrownBy(() -> AgentDatabasePrivileges.validateRuntime(runtime, schema)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(this::migrate).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void temporaryTableCannotSpoofTheDeferredUserInputConstraint() {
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
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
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
        })).isInstanceOf(RuntimeException.class);
        assertThat(admin.queryForObject("select count(*) from agent.agent_run", Integer.class)).isZero();
        assertThat(admin.queryForObject("select count(*) from agent.session_event", Integer.class)).isZero();
    }

    @Test
    void onlyHealthIsPublicAndDatabaseFailureChangesHealthToUnavailable() throws Exception {
        migrate();
        try (var context = start(runtimeRole, true)) {
            int port = ((WebServerApplicationContext) context).getWebServer().getPort();
            var client = HttpClient.newHttpClient();
            String base = "http://127.0.0.1:" + port;
            var health = client.send(HttpRequest.newBuilder(URI.create(base + "/actuator/health")).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(health.statusCode()).isEqualTo(200);
            assertThat(health.body()).isEqualTo("{\"status\":\"UP\"}");
            var denied = client.send(HttpRequest.newBuilder(URI.create(base + "/api/agent/v1/sessions")).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(denied.statusCode()).isEqualTo(401);
            try (var connection = DriverManager.getConnection(adminUrl, System.getenv("SLICKFLOW_DB_USER"), System.getenv("SLICKFLOW_DB_PASSWORD"));
                 var statement = connection.createStatement()) {
                statement.execute("drop database " + database + " with (force)");
            }
            var unavailable = client.send(HttpRequest.newBuilder(URI.create(base + "/actuator/health"))
                    .timeout(Duration.ofSeconds(15)).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(unavailable.statusCode()).isEqualTo(503);
            assertThat(unavailable.body()).isEqualTo("{\"status\":\"DOWN\"}");
        }
    }
}
