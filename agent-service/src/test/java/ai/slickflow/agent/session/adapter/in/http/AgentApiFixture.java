package ai.slickflow.agent.session.adapter.in.http;

import ai.slickflow.agent.AgentApplication;
import ai.slickflow.agent.AgentDatabaseMigrator;
import ai.slickflow.agent.model.ModelFixtures;
import ai.slickflow.agent.model.adapter.out.persistence.JdbcProfileStore;
import ai.slickflow.agent.model.application.port.in.Models;
import ai.slickflow.agent.model.domain.InferenceState.Completion;
import ai.slickflow.agent.model.domain.InferenceState.QualificationReport;
import ai.slickflow.agent.model.domain.InferenceState.Request;
import ai.slickflow.agent.model.domain.ModelFailure;
import ai.slickflow.agent.model.domain.ModelFailure.Code;
import ai.slickflow.agent.model.domain.ModelProfile;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.assertThat;

/** Unique test databases/roles and an isolated public-key server; no live identity/model provider. */
abstract class AgentApiFixture {
    protected static final String ISSUER = "https://issuer.example.invalid";
    protected static final String AUDIENCE = "agent-test";
    protected static final String SCOPES = "agent.sessions.read agent.sessions.write agent.models.read";
    protected static final ModelProfile PROFILE = ModelFixtures.profile();
    protected static final ConcurrentLinkedQueue<String> JDBC_THREADS = new ConcurrentLinkedQueue<>();
    protected static final AtomicBoolean PROFILE_AVAILABLE = new AtomicBoolean(true);
    protected static final AtomicInteger PROFILE_LOOKUPS = new AtomicInteger();
    protected final JsonMapper json = new JsonMapper();
    protected final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    protected final UUID project = UUID.randomUUID();
    protected final UUID otherProject = UUID.randomUUID();
    protected String ownerToken;
    protected String serviceToken;
    protected String foreignToken;
    protected String workerToken;
    protected String readerToken;
    protected JdbcTemplate admin;
    protected ConfigurableApplicationContext context;
    protected String base;
    protected RSAKey key;
    private HttpServer jwks;
    private String adminUrl;
    private String database;
    private String ownerRole;
    private String runtimeRole;
    private String ownerPassword;
    private String runtimePassword;
    private String databaseUrl;

    @BeforeEach
    void isolatedDatabaseIdentityAndApi() throws Exception {
        PROFILE_AVAILABLE.set(true);
        PROFILE_LOOKUPS.set(0);
        JDBC_THREADS.clear();
        adminUrl = System.getenv("SLICKFLOW_DB_URL");
        assertThat(adminUrl).as("Use the disposable agent verification entry point").isNotBlank();
        var suffix = UUID.randomUUID().toString().replace("-", "");
        database = "agent_api_" + suffix;
        ownerRole = "api_owner_" + suffix;
        runtimeRole = "api_runtime_" + suffix;
        ownerPassword = UUID.randomUUID().toString();
        runtimePassword = UUID.randomUUID().toString();
        try (var connection = DriverManager.getConnection(adminUrl, System.getenv("SLICKFLOW_DB_USER"), System.getenv("SLICKFLOW_DB_PASSWORD"));
             var sql = connection.createStatement()) {
            sql.execute("create role " + ownerRole + " login password '" + ownerPassword + "'");
            sql.execute("create role " + runtimeRole + " login password '" + runtimePassword + "'");
            sql.execute("create database " + database + " owner " + ownerRole);
        }
        databaseUrl = adminUrl.substring(0, adminUrl.lastIndexOf('/') + 1) + database + "?currentSchema=agent";
        var owner = new DriverManagerDataSource(databaseUrl, ownerRole, ownerPassword);
        AgentDatabaseMigrator.migrate(owner, databaseUrl, runtimeRole);
        var runtime = new DriverManagerDataSource(databaseUrl, runtimeRole, runtimePassword);
        new JdbcProfileStore(new JdbcTemplate(runtime), new JdbcTransactionManager(runtime)).installAll(List.of(PROFILE));
        admin = new JdbcTemplate(new DriverManagerDataSource(databaseUrl, System.getenv("SLICKFLOW_DB_USER"), System.getenv("SLICKFLOW_DB_PASSWORD")));
        key = new RSAKeyGenerator(2048).keyID("isolated-fixture").generate();
        jwks = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        jwks.createContext("/jwks", exchange -> {
            byte[] body = new JWKSet(key.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) { output.write(body); }
        });
        jwks.start();
        ownerToken = token(key, ISSUER, AUDIENCE, "owner-a", SCOPES, Instant.now().plusSeconds(300));
        serviceToken = token(key, ISSUER, AUDIENCE, "service-a", SCOPES, Instant.now().plusSeconds(300));
        foreignToken = token(key, ISSUER, AUDIENCE, "foreign-service", SCOPES, Instant.now().plusSeconds(300));
        workerToken = token(key, ISSUER, AUDIENCE, "worker-a", SCOPES, Instant.now().plusSeconds(300));
        readerToken = token(key, ISSUER, AUDIENCE, "reader-a", SCOPES, Instant.now().plusSeconds(300));
        startApi();
        JDBC_THREADS.clear();
    }

    @AfterEach
    void removeOnlyOwnedFixtures() throws Exception {
        if (context != null) context.close();
        if (jwks != null) jwks.stop(0);
        if (database == null) return;
        try (var connection = DriverManager.getConnection(adminUrl, System.getenv("SLICKFLOW_DB_USER"), System.getenv("SLICKFLOW_DB_PASSWORD"));
             var sql = connection.createStatement()) {
            sql.execute("drop database if exists " + database + " with (force)");
            if (runtimeRole != null) sql.execute("drop role if exists " + runtimeRole);
            if (ownerRole != null) sql.execute("drop role if exists " + ownerRole);
        }
    }

    protected void startApi(String... additionalSettings) {
        var args = new ArrayList<>(List.of("--server.port=0", "--server.address=127.0.0.1", "--logging.level.root=ERROR",
                "--slickflow.agent.database.url=" + databaseUrl,
                "--slickflow.agent.database.username=" + runtimeRole,
                "--slickflow.agent.database.password=" + runtimePassword,
                "--slickflow.agent.api.enabled=true", "--slickflow.agent.api.issuer=" + ISSUER,
                "--slickflow.agent.api.audience=" + AUDIENCE,
                "--slickflow.agent.api.jwk-set-uri=http://127.0.0.1:" + jwks.getAddress().getPort() + "/jwks",
                "--slickflow.agent.api.allow-http-loopback-jwks=true"));
        grant(args, 0, "owner-a", "USER", List.of(project), true);
        grant(args, 1, "service-a", "SERVICE", List.of(project), true);
        grant(args, 2, "foreign-service", "SERVICE", List.of(otherProject), true);
        grant(args, 3, "worker-a", "WORKER", List.of(project), true);
        grant(args, 4, "reader-a", "SERVICE", List.of(project), false);
        args.addAll(List.of(additionalSettings));
        context = new SpringApplicationBuilder(AgentApplication.class, Fixtures.class)
                .web(WebApplicationType.REACTIVE).run(args.toArray(String[]::new));
        base = "http://127.0.0.1:" + ((WebServerApplicationContext) context).getWebServer().getPort();
    }

    private void grant(List<String> args, int index, String subject, String kind, List<UUID> projects, boolean write) {
        var prefix = "--slickflow.agent.api.grants[" + index + "].";
        args.add(prefix + "subject=" + subject);
        args.add(prefix + "kind=" + kind);
        args.add(prefix + "permissions[0]=SESSION_READ");
        args.add(prefix + "permissions[1]=PROFILE_READ");
        if (write) args.add(prefix + "permissions[2]=SESSION_WRITE");
        for (int i = 0; i < projects.size(); i++) {
            args.add(prefix + "projects[" + i + "].id=" + projects.get(i));
            args.add(prefix + "projects[" + i + "].profiles[0]=" + PROFILE.id());
        }
    }

    protected String token(RSAKey signingKey, String issuer, String audience, String subject, String scope, Instant expiry) throws JOSEException {
        var claims = new JWTClaimsSet.Builder().issuer(issuer).audience(audience).subject(subject)
                .claim("scope", scope).notBeforeTime(Date.from(Instant.now().minusSeconds(5)));
        if (expiry != null) claims.expirationTime(Date.from(expiry));
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("isolated-fixture").build(), claims.build());
        jwt.sign(new RSASSASigner(signingKey));
        return jwt.serialize();
    }

    protected HttpRequest request(String method, String path, String token, String body, UUID key, String ifMatch) {
        var builder = HttpRequest.newBuilder(URI.create(base + "/api/agent/v1" + path)).timeout(Duration.ofSeconds(20));
        if (token != null) builder.header("Authorization", "Bearer " + token);
        if (key != null) builder.header("Idempotency-Key", key.toString());
        if (ifMatch != null) builder.header("If-Match", ifMatch);
        if (body != null) builder.header("Content-Type", "application/json");
        return builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body)).build();
    }

    protected HttpResponse<String> send(String method, String path, String token, String body, UUID key, String ifMatch) throws Exception {
        return http.send(request(method, path, token, body, key, ifMatch), HttpResponse.BodyHandlers.ofString());
    }

    protected String createBody(UUID projectId, String title) { return json.writeValueAsString(Map.of("projectId", projectId, "title", title)); }
    protected String runBody(String message) { return json.writeValueAsString(Map.of("profileId", PROFILE.id(), "input", Map.of("message", message))); }
    protected JsonNode tree(HttpResponse<String> response) { return json.readTree(response.body()); }
    protected UUID createdSession(String token, UUID projectId) throws Exception {
        var response = send("POST", "/sessions", token, createBody(projectId, "synthetic fixture"), UUID.randomUUID(), null);
        if (response.statusCode() != 201) throw new AssertionError("Fixture session creation failed: " + response.statusCode() + " " + response.body());
        return UUID.fromString(tree(response).path("id").stringValue());
    }
    protected int count(String table) { return admin.queryForObject("select count(*) from agent." + table, Integer.class); }

    @TestConfiguration(proxyBeanMethods = false)
    static class Fixtures {
        @Bean @Primary Models syntheticModels() {
            return new Models() {
                @Override public void importProfiles() { throw new AssertionError("Startup must not invoke model import"); }
                @Override public ModelProfile resolve(UUID id) {
                    PROFILE_LOOKUPS.incrementAndGet();
                    if (!PROFILE_AVAILABLE.get()) throw new ModelFailure(Code.UNQUALIFIED);
                    if (!PROFILE.id().equals(id)) throw new ModelFailure(Code.NOT_FOUND);
                    return PROFILE;
                }
                @Override public Completion complete(UUID id, Request request) { throw new AssertionError("API must never invoke inference"); }
                @Override public Completion completePinned(UUID id, String fingerprint, Request request) {
                    throw new AssertionError("API must never invoke inference");
                }
                @Override public QualificationReport qualify(UUID id) { throw new AssertionError("API must never qualify a deployment"); }
            };
        }
        @Bean static BeanPostProcessor jdbcThreads() {
            return new BeanPostProcessor() {
                @Override public Object postProcessAfterInitialization(Object bean, String name) {
                    if (bean instanceof JdbcTemplate template && !(bean instanceof ThreadRecordingJdbcTemplate))
                        return new ThreadRecordingJdbcTemplate(template.getDataSource());
                    return bean;
                }
            };
        }
    }

    private static final class ThreadRecordingJdbcTemplate extends JdbcTemplate {
        private ThreadRecordingJdbcTemplate(DataSource source) { super(source); }
        @Override protected void applyStatementSettings(Statement statement) throws SQLException {
            JDBC_THREADS.add(Thread.currentThread().getName());
            super.applyStatementSettings(statement);
        }
    }
}
