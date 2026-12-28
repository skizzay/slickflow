package ai.slickflow.agent.model.adapter.out.persistence;

import ai.slickflow.agent.AgentDatabaseMigrator;
import ai.slickflow.agent.model.domain.ModelFailure;
import ai.slickflow.agent.model.domain.ModelFailure.Code;
import ai.slickflow.agent.model.domain.ModelProfile;
import ai.slickflow.agent.model.domain.ModelProfile.Capabilities;
import ai.slickflow.agent.model.domain.ModelProfile.Generation;
import ai.slickflow.agent.model.domain.ModelProfile.Identity;
import ai.slickflow.agent.model.domain.ModelProfile.Limits;
import java.sql.DriverManager;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/** PostgreSQL constraints/transactions are verified on disposable databases, never mocked. */
class JdbcProfileStoreIntegrationTest {
    private static final String PASSWORD = "isolated-model-fixture-only";
    private String adminUrl;
    private String database;
    private String runtimeRole;
    private JdbcTemplate admin;
    private JdbcTemplate runtime;
    private JdbcProfileStore store;

    @BeforeEach
    void disposableDatabase() throws Exception {
        adminUrl = System.getenv("SLICKFLOW_DB_URL");
        assertThat(adminUrl).as("Use the isolated agent verification entry point").isNotBlank();
        String suffix = UUID.randomUUID().toString().replace("-", "");
        database = "model_store_" + suffix;
        runtimeRole = "model_runtime_" + suffix;
        try (var connection = DriverManager.getConnection(adminUrl, System.getenv("SLICKFLOW_DB_USER"), System.getenv("SLICKFLOW_DB_PASSWORD"));
             var statement = connection.createStatement()) {
            statement.execute("create role " + runtimeRole + " login password '" + PASSWORD + "'");
            statement.execute("create database " + database);
        }
        String url = adminUrl.substring(0, adminUrl.lastIndexOf('/') + 1) + database + "?currentSchema=agent";
        var ownerSource = new DriverManagerDataSource(url, System.getenv("SLICKFLOW_DB_USER"), System.getenv("SLICKFLOW_DB_PASSWORD"));
        AgentDatabaseMigrator.migrate(ownerSource, url, runtimeRole);
        var runtimeSource = new DriverManagerDataSource(url, runtimeRole, PASSWORD);
        admin = new JdbcTemplate(ownerSource);
        runtime = new JdbcTemplate(runtimeSource);
        store = new JdbcProfileStore(runtime, new JdbcTransactionManager(runtimeSource));
    }

    @AfterEach
    void removeDisposableDatabase() throws Exception {
        if (database == null) return;
        try (var connection = DriverManager.getConnection(adminUrl, System.getenv("SLICKFLOW_DB_USER"), System.getenv("SLICKFLOW_DB_PASSWORD"));
             var statement = connection.createStatement()) {
            statement.execute("drop database if exists " + database + " with (force)");
            statement.execute("drop role if exists " + runtimeRole);
        }
    }

    @Test
    void repeatedImportAndNewRevisionPreserveExactHistoricalProfiles() {
        // Arrange
        var first = profile(UUID.randomUUID(), "fixture", 1);
        var second = profile(UUID.randomUUID(), "fixture", 2);
        // Act
        store.installAll(List.of(first));
        store.installAll(List.of(first));
        store.installAll(List.of(second));
        var restarted = new JdbcProfileStore(runtime, new JdbcTransactionManager(runtime.getDataSource()));
        var storedFirst = restarted.find(first.id());
        var storedSecond = restarted.find(second.id());
        var missing = restarted.find(UUID.randomUUID());
        int persistedCount = count();
        Throwable mutation = catchThrowable(() -> runtime.update("update model_profile_revision set revision=3 where id=?", first.id()));
        // Assert
        assertThat(storedFirst).contains(first);
        assertThat(storedSecond).contains(second);
        assertThat(missing).isEmpty();
        assertThat(persistedCount).isEqualTo(2);
        assertThat(mutation).isInstanceOf(RuntimeException.class);
    }

    @Test
    void conflictingRevisionRollsBackEveryNewProfileInTheImport() {
        // Arrange
        var existing = profile(UUID.randomUUID(), "fixture", 1);
        var provisional = profile(UUID.randomUUID(), "other", 1);
        var conflict = profile(UUID.randomUUID(), "fixture", 1);
        store.installAll(List.of(existing));
        // Act
        Throwable failure = catchThrowable(() -> store.installAll(List.of(provisional, conflict)));
        var retainedExisting = store.find(existing.id());
        var rolledBackProvisional = store.find(provisional.id());
        int persistedCount = count();
        // Assert
        assertThat(failure).isInstanceOf(ModelFailure.class);
        assertThat(((ModelFailure) failure).code()).isEqualTo(Code.CONFLICT);
        assertThat(retainedExisting).contains(existing);
        assertThat(rolledBackProvisional).isEmpty();
        assertThat(persistedCount).isEqualTo(1);
    }

    @Test
    void persistedManifestCorruptionAndLegacyMetadataFailSafelyWithoutRewritingRows() {
        // Arrange
        var profile = profile(UUID.randomUUID(), "fixture", 1);
        store.installAll(List.of(profile));
        admin.update("update model_profile_revision set digest=? where id=?", "c".repeat(64), profile.id());
        UUID legacy = UUID.randomUUID();
        admin.update("insert into model_profile_revision(id,profile_key,revision,configuration,digest) values (?,'legacy',1,'{\"fixture\":\"legacy\"}',?)",
                legacy, "d".repeat(64));
        // Act
        Throwable corrupted = catchThrowable(() -> store.find(profile.id()));
        Throwable unsupported = catchThrowable(() -> store.find(legacy));
        String retainedMetadata = admin.queryForObject("select configuration->>'fixture' from model_profile_revision where id=?", String.class, legacy);
        int persistedCount = count();
        // Assert
        assertThat(corrupted).isInstanceOf(ModelFailure.class).hasMessage("Model operation failed: UNAVAILABLE").hasNoCause();
        assertThat(unsupported).isInstanceOf(ModelFailure.class).hasMessage("Model operation failed: UNAVAILABLE").hasNoCause();
        assertThat(retainedMetadata).isEqualTo("legacy");
        assertThat(persistedCount).isEqualTo(2);
    }

    @Test
    void concurrentIdenticalImportsCommitOneImmutableRevision() throws Exception {
        // Arrange
        var profile = profile(UUID.randomUUID(), "fixture", 1);
        // Act
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> store.installAll(List.of(profile)));
            var second = workers.submit(() -> store.installAll(List.of(profile)));
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);
        }
        var stored = store.find(profile.id());
        int persistedCount = count();
        // Assert
        assertThat(stored).contains(profile);
        assertThat(persistedCount).isEqualTo(1);
    }

    private int count() { return admin.queryForObject("select count(*) from model_profile_revision", Integer.class); }
    private ModelProfile profile(UUID id, String key, long revision) {
        return new ModelProfile(id, key, revision, "fixture",
                new Identity("fixture-model", "a".repeat(64), "Q4_K_M", List.of(), "fixture-build", "b".repeat(64), "openai-chat-v1"),
                new Limits(4096, 128, 65536, 65536, 1, 1000), new Generation(0, 1, 0, List.of()),
                new Capabilities(false, true), "");
    }
}
