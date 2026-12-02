package ai.slickflow.controlplane;

import ai.slickflow.controlplane.maintenance.BootstrapRemoval;
import ai.slickflow.controlplane.maintenance.BootstrapRemoval.Plan;
import ai.slickflow.controlplane.maintenance.BootstrapRemoval.State;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.repository.ProcessDefinition;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.ColumnMapRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Real PostgreSQL is required: no H2 fallback and no skipped container-dependent assertions. */
class BootstrapIntegrationTest {
    private String adminUrl;
    private String url;
    private String database;
    private String runtimeRole;
    private String login;
    private String loginPassword;
    private final String user = System.getenv("SLICKFLOW_DB_USER");
    private final String password = System.getenv("SLICKFLOW_DB_PASSWORD");

    @BeforeEach
    void createDatabase() throws Exception {
        adminUrl = System.getenv("SLICKFLOW_DB_URL");
        login = user;
        loginPassword = password;
        assertThat(adminUrl).as("Run scripts/verify-bootstrap.sh or supply a disposable PostgreSQL admin database").isNotBlank();
        database = "bootstrap_" + UUID.randomUUID().toString().replace("-", "");
        url = adminUrl.substring(0, adminUrl.lastIndexOf('/') + 1) + database + "?currentSchema=slickflow";
        try (var connection = DriverManager.getConnection(adminUrl, user, password);
             var statement = connection.createStatement()) {
            statement.execute("create database " + database);
        }
    }

    @AfterEach
    void dropDatabase() throws Exception {
        if (database == null) return;
        try (var connection = DriverManager.getConnection(adminUrl, user, password);
             var statement = connection.createStatement()) {
            statement.execute("drop database if exists " + database + " with (force)");
            if (runtimeRole != null) statement.execute("drop role if exists " + runtimeRole);
        }
    }

    private ConfigurableApplicationContext start(boolean migrate, String... extra) {
        if (migrate) {
            DatabaseMigrator.migrate(new DriverManagerDataSource(url, login, loginPassword),
                    new DatabaseSchemas("slickflow", "flowable"));
        }
        return new SpringApplicationBuilder(ControlPlaneApplication.class).web(WebApplicationType.NONE)
                .run(arguments(extra));
    }

    private String[] arguments(String... extra) {
        var arguments = new ArrayList<>(List.of(
                "--spring.datasource.url=" + url, "--spring.datasource.username=" + login,
                "--spring.datasource.password=" + loginPassword,
                "--logging.level.root=ERROR"));
        arguments.addAll(List.of(extra));
        return arguments.toArray(String[]::new);
    }

    @Test
    void emptyDatabaseMigratesAndRestartsWithoutDeployingOrLosingData() throws Exception {
        try (var context = start(true)) {
            var jdbc = context.getBean(JdbcTemplate.class);
            assertThat(jdbc.queryForObject("select count(*) from flyway_schema_history where success and version is not null", Integer.class)).isEqualTo(1);
            assertThat(jdbc.queryForObject("select count(*) from information_schema.tables where table_schema='slickflow' and table_name <> 'flyway_schema_history'", Integer.class)).isEqualTo(14);
            assertThat(jdbc.queryForObject("select count(*) from information_schema.tables where table_schema='flowable'", Integer.class)).isPositive();
            jdbc.update("insert into repository(id,github_id,full_name) values (?,1,'public/fixture')", UUID.randomUUID());
            assertNoWorkflowsOrExecution(context);
        }
        try (var ignored = start(true)) { /* Repeated migrations are a no-op. */ }
        try (var context = start(false)) {
            var jdbc = context.getBean(JdbcTemplate.class);
            assertThat(jdbc.queryForObject("select full_name from repository", String.class)).isEqualTo("public/fixture");
            assertNoWorkflowsOrExecution(context);
            assertThat(readWorkflowInventory())
                    .containsEntry("workflow_registrations", 0L)
                    .containsEntry("engine_definitions", 0L)
                    .containsEntry("runtime_instances", 0L)
                    .containsEntry("domain_runs", 0L)
                    .containsEntry("historic_instances", 0L)
                    .containsEntry("flyway_versioned_rows", 1L)
                    .containsEntry("flyway_failed_rows", 0L)
                    .hasEntrySatisfying("flyway_v1_checksum", checksum -> assertThat(checksum).isInstanceOf(Integer.class))
                    .hasEntrySatisfying("flowable_schema_version", version -> assertThat(version).asString().startsWith("8."));
        }
    }

    @Test
    void bootstrapRemovalPreservesInboxAndGrantsAcrossRestartAndRejectsRepeatMutation() throws Exception {
        Plan plan;
        try (var context = start(true)) {
            plan = prepareBootstrapRemoval(context);
            var jdbc = context.getBean(JdbcTemplate.class);
            jdbc.execute("grant usage on schema slickflow to public");
            jdbc.execute("grant select on webhook_inbox to public");
        }
        var operation = bootstrapRemoval();
        var before = operation.inspect(plan);
        assertThat(before.state()).isEqualTo(State.ORIGINAL);
        operation.remove(plan, before.preservationSha256());
        var target = operation.inspect(plan);
        assertThat(target.state()).isEqualTo(State.TARGET);
        assertThat(target.preservationSha256()).isEqualTo(before.preservationSha256());
        assertThatThrownBy(() -> operation.remove(plan, before.preservationSha256()))
                .isInstanceOf(IllegalStateException.class);

        try (var context = start(false)) {
            assertNoWorkflowsOrExecution(context);
            assertThat(context.getBean(JdbcTemplate.class).queryForMap(
                    "select state, payload_sha256, metadata->>'source' as source from webhook_inbox"))
                    .containsEntry("state", "RECEIVED")
                    .containsEntry("payload_sha256", "a".repeat(64))
                    .containsEntry("source", "fixture");
            assertThat(context.getBean(JdbcTemplate.class).queryForObject(
                    "select has_table_privilege('public', 'webhook_inbox', 'select')", Boolean.class)).isTrue();
        }
        assertThat(operation.inspect(plan)).isEqualTo(target);
    }

    @Test
    void bootstrapRemovalRejectsChangedIdentityOrPreservationEvidenceAndStoredHistory() throws Exception {
        try (var context = start(true)) {
            var plan = prepareBootstrapRemoval(context);
            var operation = bootstrapRemoval();
            var original = operation.inspect(plan);
            var wrongId = new Plan(1, plan.database(), plan.domainSchema(), plan.engineSchema(),
                    plan.postgresqlVersion(), plan.flywayV1Checksum(), plan.flowableSchemaVersion(),
                    plan.definitionId(), plan.deploymentId(), "wrong-resource-fixture", plan.contentSha256());
            assertThatThrownBy(() -> operation.remove(wrongId, original.preservationSha256()))
                    .isInstanceOf(IllegalStateException.class);
            var jdbc = context.getBean(JdbcTemplate.class);
            jdbc.update("update flowable.act_ge_bytearray set bytes_ = bytes_ || '20'::bytea");
            assertThatThrownBy(() -> operation.remove(plan, original.preservationSha256()))
                    .isInstanceOf(IllegalStateException.class);
            jdbc.update("update flowable.act_ge_bytearray set bytes_ = substring(bytes_ from 1 for length(bytes_) - 2)");
            jdbc.update("update webhook_inbox set metadata = '{\"source\":\"changed\"}'::jsonb");
            assertThatThrownBy(() -> operation.remove(plan, original.preservationSha256()))
                    .isInstanceOf(IllegalStateException.class);
            var changed = operation.inspect(plan);
            assertThat(changed.state()).isEqualTo(State.ORIGINAL);
            assertThat(changed.preservationSha256()).isNotEqualTo(original.preservationSha256());

            var engine = context.getBean(ProcessEngine.class);
            var run = engine.getRuntimeService().startProcessInstanceById(plan.definitionId());
            engine.getRuntimeService().deleteProcessInstance(run.getId(), "fixture stopped");
            assertThat(engine.getHistoryService().createHistoricProcessInstanceQuery().count()).isEqualTo(1);
            assertThatThrownBy(() -> operation.remove(plan, changed.preservationSha256()))
                    .isInstanceOf(IllegalStateException.class);
            assertThat(engine.getRepositoryService().createDeploymentQuery().count()).isEqualTo(1);
            assertThat(engine.getHistoryService().createHistoricProcessInstanceQuery().count()).isEqualTo(1);
        }
    }

    @Test
    void bootstrapRemovalRollsBackActualEngineDeletionWhenDomainStepCannotFinish() throws Exception {
        try (var context = start(true)) {
            var plan = prepareBootstrapRemoval(context);
            var operation = bootstrapRemoval();
            var before = operation.inspect(plan);
            var dataSource = context.getBean(DataSource.class);
            var engine = context.getBean(ProcessEngine.class);
            var transactionManager = new JdbcTransactionManager(dataSource);
            var jdbc = context.getBean(JdbcTemplate.class);
            var failed = BootstrapMaintenanceCommand.operation(dataSource, transactionManager, id -> {
                engine.getRepositoryService().deleteDeployment(id, false);
                assertThat(jdbc.queryForObject("select count(*) from flowable.act_re_procdef", Long.class)).isZero();
                throw new IllegalStateException("fixture interruption after Flowable deletion");
            });
            assertThatThrownBy(() -> failed.remove(plan, before.preservationSha256()))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("fixture interruption after Flowable deletion");
            assertThat(operation.inspect(plan)).isEqualTo(before);
            operation.remove(plan, before.preservationSha256());
            assertThat(operation.inspect(plan).state()).isEqualTo(State.TARGET);
        }
    }

    @Test
    void bootstrapRemovalFailsClosedWhenOtherWriterHoldsTableLock() throws Exception {
        Plan plan;
        try (var context = start(true)) {
            plan = prepareBootstrapRemoval(context);
        }
        var operation = bootstrapRemoval();
        var before = operation.inspect(plan);
        try (var competing = DriverManager.getConnection(url, login, loginPassword);
             var statement = competing.createStatement()) {
            competing.setAutoCommit(false);
            statement.execute("lock table slickflow.webhook_inbox in row exclusive mode");
            assertThatThrownBy(() -> operation.remove(plan, before.preservationSha256()))
                    .rootCause().isInstanceOfSatisfying(SQLException.class,
                            error -> assertThat(error.getSQLState()).isEqualTo("55P03"));
            competing.rollback();
        }
        assertThat(operation.inspect(plan)).isEqualTo(before);
    }

    private BootstrapRemoval bootstrapRemoval() {
        return BootstrapMaintenanceCommand.operation(new DriverManagerDataSource(url, login, loginPassword),
                new DatabaseSchemas("slickflow", "flowable"));
    }

    private Plan prepareBootstrapRemoval(ConfigurableApplicationContext context) throws Exception {
        var definition = WorkflowFixtures.bootstrap(context);
        var jdbc = context.getBean(JdbcTemplate.class);
        jdbc.update("""
                insert into webhook_inbox (delivery_id, event_type, payload_sha256, payload_bytes, metadata)
                values (?, 'issues', ?, 10, '{"source":"fixture"}'::jsonb)
                """, UUID.randomUUID(), "a".repeat(64));
        return new Plan(1, database, "slickflow", "flowable",
                jdbc.queryForObject("select current_setting('server_version_num')::integer", Integer.class),
                jdbc.queryForObject("select checksum from flyway_schema_history where version = '1'", Integer.class),
                jdbc.queryForObject("select value_ from flowable.act_ge_property where name_ = 'schema.version'", String.class),
                definition.id(), jdbc.queryForObject("select id_ from flowable.act_re_deployment", String.class),
                jdbc.queryForObject("select id_ from flowable.act_ge_bytearray", String.class), definition.digest());
    }

    @Test
    void workflowInventoryFailsWhenSchemaIsMissing() {
        assertThatThrownBy(this::readWorkflowInventory)
                .isInstanceOfSatisfying(SQLException.class, error ->
                        assertThat(error.getSQLState()).isEqualTo("42P01"));
    }

    @Test
    void retainedDefinitionsAndHistorySurviveDefaultRestart() throws Exception {
        String instance;
        String definition;
        List<String> engineDefinitions;
        List<Map<String, Object>> registry;
        Map<String, Object> runRow;
        UUID run = UUID.randomUUID();
        try (var context = start(true)) {
            var jdbc = context.getBean(JdbcTemplate.class);
            var engine = context.getBean(ProcessEngine.class);
            UUID repository = UUID.randomUUID(), epic = UUID.randomUUID(), story = UUID.randomUUID();
            jdbc.update("insert into repository(id,github_id,full_name) values (?,1,'public/fixture')", repository);
            jdbc.update("insert into epic(id,repository_id,issue_number) values (?,?,1)", epic, repository);
            jdbc.update("insert into story(id,epic_id,repository_id,issue_number) values (?,?,?,7)", story, epic, repository);
            definition = WorkflowFixtures.bootstrap(context).id();
            assertThat(readWorkflowInventory())
                    .containsEntry("workflow_registrations", 1L)
                    .containsEntry("engine_definitions", 1L)
                    .containsEntry("runtime_instances", 0L)
                    .containsEntry("domain_runs", 0L)
                    .containsEntry("historic_instances", 0L);
            var transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            String pinnedDefinition = definition;
            instance = transaction.execute(status -> {
                var process = engine.getRuntimeService().startProcessInstanceById(pinnedDefinition,
                        Map.of("planRevision", "fixture-plan-v1", "configurationDigest", "a".repeat(64)));
                jdbc.update("insert into workflow_run(id,story_id,workflow_key,workflow_version,process_definition_id,process_instance_id,plan_revision,configuration_sha256,approval_id,approved_by,approved_at) "
                        + "values (?,?,'bootstrap',1,?,?,?, ?,?,'test-fixture-not-human-approval',now())",
                        run, story, pinnedDefinition, process.getId(), "fixture-plan-v1", "a".repeat(64), UUID.randomUUID());
                return process.getId();
            });
            // Exercise the domain uniqueness constraint with distinct opaque engine IDs.
            String copy = "insert into workflow_run(id,story_id,workflow_key,workflow_version,process_definition_id,process_instance_id,"
                    + "plan_revision,configuration_sha256,approval_id,approved_by,approved_at) "
                    + "select ?,story_id,workflow_key,workflow_version,process_definition_id,?,plan_revision,configuration_sha256,"
                    + "approval_id,approved_by,approved_at from workflow_run where id=?";
            assertThatThrownBy(() -> jdbc.update(copy, UUID.randomUUID(), UUID.randomUUID().toString(), run))
                    .isInstanceOf(DataIntegrityViolationException.class);
            UUID another = UUID.randomUUID();
            assertThat(jdbc.update(copy.replace("approval_id,approved_by,approved_at from", "?,approved_by,approved_at from"),
                    another, UUID.randomUUID().toString(), UUID.randomUUID(), run)).isEqualTo(1);
            jdbc.update("delete from workflow_run where id=?", another);
            // Simulate deployment v2. It must not migrate an already-running v1 instance.
            String xml = """
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" targetNamespace="test">
                  <process id="bootstrap" isExecutable="true"><startEvent id="start"/>
                    <sequenceFlow id="f" sourceRef="start" targetRef="waitV2"/>
                    <receiveTask id="waitV2"/>
                  </process>
                </definitions>
                """;
            var deployment = engine.getRepositoryService().createDeployment().addString("fixture-v2.bpmn20.xml", xml).deploy();
            var secondDefinition = engine.getRepositoryService().createProcessDefinitionQuery()
                    .deploymentId(deployment.getId()).singleResult();
            engine.getRepositoryService().suspendProcessDefinitionById(secondDefinition.getId());
            // Default startup must also preserve metadata for definitions it does not recognize.
            jdbc.update("update workflow_definition set content_sha256=?", "0".repeat(64));
            registry = jdbc.queryForList("select * from workflow_definition");
            runRow = jdbc.queryForMap("select * from workflow_run where id=?", run);
            engineDefinitions = engine.getRepositoryService().createProcessDefinitionQuery().list().stream()
                    .map(ProcessDefinition::getId).toList();
            assertThat(engineDefinitions).hasSize(2);
            assertThat(engine.getHistoryService().createHistoricProcessInstanceQuery().processInstanceId(instance).count()).isEqualTo(1);
        }
        try (var context = start(false)) {
            var engine = context.getBean(ProcessEngine.class);
            var jdbc = context.getBean(JdbcTemplate.class);
            assertThat(jdbc.queryForList("select * from workflow_definition")).isEqualTo(registry);
            assertThat(jdbc.queryForMap("select * from workflow_run where id=?", run)).isEqualTo(runRow);
            assertThat(engine.getRepositoryService().createProcessDefinitionQuery().list())
                    .extracting(ProcessDefinition::getId).containsExactlyInAnyOrderElementsOf(engineDefinitions);
            var history = engine.getHistoryService().createHistoricProcessInstanceQuery().processInstanceId(instance).singleResult();
            assertThat(history.getProcessDefinitionId()).isEqualTo(definition);
            var process = engine.getRuntimeService().createProcessInstanceQuery().processInstanceId(instance).singleResult();
            assertThat(process.getProcessDefinitionId()).isEqualTo(definition);
            assertThat(engine.getRuntimeService().getActiveActivityIds(instance)).containsExactly("awaitImplementation");
            assertThat(engine.getRuntimeService().getVariable(instance, "planRevision")).isEqualTo("fixture-plan-v1");
            var row = jdbc.queryForMap("select * from workflow_run where id=?", run);
            assertThat(row).containsEntry("process_definition_id", definition)
                    .containsEntry("plan_revision", "fixture-plan-v1")
                    .containsEntry("configuration_sha256", "a".repeat(64))
                    .containsEntry("approved_by", "test-fixture-not-human-approval");
            assertThat(jdbc.queryForObject("select state from story", String.class)).isEqualTo("DRAFT");
            assertThat(readWorkflowInventory())
                    .containsEntry("workflow_registrations", 1L)
                    .containsEntry("engine_deployments", 2L)
                    .containsEntry("engine_definitions", 2L)
                    .containsEntry("active_engine_definitions", 1L)
                    .containsEntry("suspended_engine_definitions", 1L)
                    .containsEntry("unknown_definition_state", 0L)
                    .containsEntry("runtime_instances", 1L)
                    .containsEntry("domain_runs", 1L)
                    .containsEntry("historic_instances", 1L)
                    .containsEntry("ended_historic_instances", 0L)
                    .containsEntry("registrations_without_definition", 0L)
                    .containsEntry("runs_without_definition", 0L)
                    .containsEntry("runtime_instances_without_definition", 0L)
                    .containsEntry("historic_instances_without_definition", 0L);
            jdbc.update("insert into workflow_definition values ('unmatched', 1, ?, 'missing-fixture')", "f".repeat(64));
            assertThat(readWorkflowInventory())
                    .containsEntry("workflow_registrations", 2L)
                    .containsEntry("engine_definitions", 2L)
                    .containsEntry("registrations_without_definition", 1L);
        }
    }

    private Map<String, Object> readWorkflowInventory() throws Exception {
        String inventory = Files.readString(Path.of("..", "scripts", "inventory-workflow-state.sql"));
        try (var connection = DriverManager.getConnection(url, login, loginPassword);
             var statement = connection.createStatement()) {
            boolean result = statement.execute(inventory);
            while (!result && statement.getUpdateCount() != -1) {
                result = statement.getMoreResults();
            }
            assertThat(result).as("Inventory should return one aggregate row").isTrue();
            try (var rows = statement.getResultSet()) {
                assertThat(rows.next()).isTrue();
                var row = new ColumnMapRowMapper().mapRow(rows, 0);
                assertThat(rows.next()).isFalse();
                return row;
            }
        }
    }

    @Test
    void legacyExecutionValidatesExplicitRegistrationWithoutChangingItOrStartingWork() throws Exception {
        String definition;
        try (var context = start(true)) {
            definition = WorkflowFixtures.approvedStory(context).id();
        }
        for (int startup = 0; startup < 2; startup++) {
            try (var context = start(false, "--slickflow.execution.enabled=true")) {
                var jdbc = context.getBean(JdbcTemplate.class);
                assertThat(jdbc.queryForObject("select definition_id from workflow_definition", String.class)).isEqualTo(definition);
                assertThat(jdbc.queryForMap("select input_contract_version,output_contract_version from activity_definition where activity_key='develop-story'"))
                        .containsEntry("input_contract_version", 1).containsEntry("output_contract_version", 1);
                var engine = context.getBean(ProcessEngine.class);
                assertThat(engine.getRepositoryService().createDeploymentQuery().count()).isEqualTo(1);
                assertThat(engine.getRuntimeService().createProcessInstanceQuery().count()).isZero();
                assertThat(jdbc.queryForObject("select count(*) from workflow_run", Integer.class)).isZero();
                assertThat(jdbc.queryForObject("select count(*) from job", Integer.class)).isZero();
            }
        }
    }

    @Test
    void legacyExecutionRequiresExistingRegistrationAndCannotSeedIt() {
        assertThatThrownBy(() -> start(true, "--slickflow.execution.enabled=true"))
                .hasStackTraceContaining("Approved execution requires a registered approved-story v1 workflow");
        try (var context = start(false)) {
            assertNoWorkflowsOrExecution(context);
        }
    }

    @Test
    void changedApprovedActivityContractFailsLegacyExecutionStartup() throws Exception {
        try (var context = start(true)) {
            WorkflowFixtures.approvedStory(context);
            context.getBean(JdbcTemplate.class).update("update activity_definition set input_contract_version=2 where activity_key='develop-story'");
        }
        assertThatThrownBy(() -> start(false, "--slickflow.execution.enabled=true"))
                .hasStackTraceContaining("startApprovedExecution")
                .hasStackTraceContaining("Approved activity registry requires develop-story v1 with v1 input and output contracts");
    }

    @Test
    void engineAndDomainWritesRollbackTogether() throws Exception {
        try (var context = start(true)) {
            var engine = context.getBean(ProcessEngine.class);
            var jdbc = context.getBean(JdbcTemplate.class);
            assertThat(context.getBeansOfType(PlatformTransactionManager.class)).hasSize(1);
            assertThat(context.getBean(PlatformTransactionManager.class)).isInstanceOf(JdbcTransactionManager.class);
            var transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            String definition = WorkflowFixtures.bootstrap(context).id();
            assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
                engine.getRuntimeService().startProcessInstanceById(definition);
                jdbc.update("insert into repository(id,github_id,full_name) values (?,1,'public/rollback')", UUID.randomUUID());
                throw new IllegalStateException("simulated domain rejection");
            })).isInstanceOf(IllegalStateException.class);
            assertThat(engine.getRuntimeService().createProcessInstanceQuery().count()).isZero();
            assertThat(jdbc.queryForObject("select count(*) from repository", Integer.class)).isZero();
        }
    }

    @Test
    void runtimeRefusesUninitializedDatabaseInsteadOfMigratingIt() {
        assertThatThrownBy(() -> start(false)).hasStackTraceContaining("flyway");
    }

    @Test
    void runtimeRefusesChangedMigrationChecksum() {
        try (var context = start(true)) {
            context.getBean(JdbcTemplate.class).update("update flyway_schema_history set checksum=0 where version='1'");
        }
        assertThatThrownBy(() -> start(false)).hasStackTraceContaining("checksum mismatch");
    }

    @Test
    void changedRegisteredContentFailsLegacyExecutionStartup() throws Exception {
        try (var context = start(true)) {
            WorkflowFixtures.approvedStory(context);
            context.getBean(JdbcTemplate.class).update("update workflow_definition set content_sha256=?", "0".repeat(64));
        }
        assertThatThrownBy(() -> start(false, "--slickflow.execution.enabled=true"))
                .hasStackTraceContaining("Approved workflow registry incompatible");
    }

    @Test
    void runtimeStartsWithDmlOnlyRoleAndCannotPerformDdl() throws Exception {
        runtimeRole = "runtime_" + UUID.randomUUID().toString().replace("-", "");
        String temporaryPassword = UUID.randomUUID().toString();
        var migrationSource = new DriverManagerDataSource(url, user, password);
        var admin = new JdbcTemplate(migrationSource);
        admin.execute("create role " + runtimeRole + " login password '" + temporaryPassword + "'");
        admin.execute("grant connect on database " + database + " to " + runtimeRole);
        assertThat(admin.queryForObject("select count(*) from pg_namespace where nspname in ('slickflow','flowable')", Integer.class))
                .isZero();
        var schemas = new DatabaseSchemas("slickflow", "flowable");
        DatabaseMigrator.migrate(migrationSource, schemas, runtimeRole);
        DatabaseMigrator.migrate(migrationSource, schemas, runtimeRole);
        admin.execute("create table slickflow.future_grant_fixture(id bigint generated by default as identity)");
        admin.execute("create table flowable.future_grant_fixture(id bigint generated by default as identity)");
        login = runtimeRole;
        loginPassword = temporaryPassword;
        try (var context = start(false)) {
            var jdbc = context.getBean(JdbcTemplate.class);
            jdbc.update("insert into repository(id,github_id,full_name) values (?,1,'public/dml')", UUID.randomUUID());
            jdbc.execute("insert into slickflow.future_grant_fixture default values");
            jdbc.execute("insert into flowable.future_grant_fixture default values");
            assertThatThrownBy(() -> jdbc.execute("create table slickflow.unwanted(id int)"))
                    .hasStackTraceContaining("permission denied");
            assertThatThrownBy(() -> jdbc.execute("create table flowable.unwanted(id int)"))
                    .hasStackTraceContaining("permission denied");
            assertNoWorkflowsOrExecution(context);
        }
    }

    @Test
    void missingOrUnsafeRuntimeRoleFailsBeforeCreatingSchemas() {
        var source = new DriverManagerDataSource(url, user, password);
        var schemas = new DatabaseSchemas("slickflow", "flowable");
        assertThatThrownBy(() -> DatabaseMigrator.migrate(source, schemas, "missing_runtime_fixture"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> DatabaseMigrator.migrate(source, schemas, "invalid;role"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DatabaseMigrator.migrate(source, schemas, "pg_monitor"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new JdbcTemplate(source).queryForObject(
                "select count(*) from pg_namespace where nspname in ('slickflow','flowable')", Integer.class)).isZero();
    }

    @Test
    void foreignSchemaOwnerFailsBeforeCreatingOtherSchemas() {
        runtimeRole = "runtime_" + UUID.randomUUID().toString().replace("-", "");
        var source = new DriverManagerDataSource(url, user, password);
        var jdbc = new JdbcTemplate(source);
        jdbc.execute("create role " + runtimeRole);
        jdbc.execute("create schema flowable authorization " + runtimeRole);
        assertThatThrownBy(() -> DatabaseMigrator.migrate(source,
                new DatabaseSchemas("slickflow", "flowable"), runtimeRole))
                .isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("select count(*) from pg_namespace where nspname='slickflow'", Integer.class)).isZero();
    }

    @Test
    void configuredSchemasMigrateAndRestartWithoutCreatingDefaultSchemas() throws Exception {
        url = url.replace("currentSchema=slickflow", "currentSchema=ff_domain");
        var schemas = DatabaseSchemas.fromJdbcUrl(url, "ff_engine");
        DatabaseMigrator.migrate(new DriverManagerDataSource(url, login, loginPassword), schemas);
        for (int restart = 0; restart < 2; restart++) {
            try (var context = start(false, "--slickflow.database.engine-schema=ff_engine")) {
                var jdbc = context.getBean(JdbcTemplate.class);
                assertNoWorkflowsOrExecution(context);
                try (var first = context.getBean(DataSource.class).getConnection();
                     var second = context.getBean(DataSource.class).getConnection()) {
                    assertThat(first.getSchema()).isEqualTo("ff_domain");
                    assertThat(second.getSchema()).isEqualTo("ff_domain");
                }
                assertThat(jdbc.queryForObject("select count(*) from information_schema.tables where table_schema='ff_engine'", Integer.class)).isPositive();
                assertThat(jdbc.queryForObject("select count(*) from information_schema.schemata where schema_name in ('slickflow','flowable')", Integer.class)).isZero();
            }
        }
    }

    @Test
    void initialSchemaRequiresCompleteWebhookPayloadIdentity() {
        try (var context = start(true)) {
            var jdbc = context.getBean(JdbcTemplate.class);
            assertThatThrownBy(() -> jdbc.update("insert into webhook_inbox(delivery_id,event_type,payload_bytes) values (?,'ping',2)", UUID.randomUUID()))
                    .isInstanceOf(DataIntegrityViolationException.class);
            assertThatThrownBy(() -> jdbc.update("insert into webhook_inbox(delivery_id,event_type,payload_sha256) values (?,'ping',?)", UUID.randomUUID(), "a".repeat(64)))
                    .isInstanceOf(DataIntegrityViolationException.class);
            assertThatThrownBy(() -> jdbc.update("insert into webhook_inbox(delivery_id,event_type,payload_sha256,payload_bytes) values (?,'ping',?,-1)", UUID.randomUUID(), "a".repeat(64)))
                    .isInstanceOf(DataIntegrityViolationException.class);
            assertThat(jdbc.queryForObject("select count(*) from webhook_inbox", Integer.class)).isZero();
        }
    }

    @Test
    void httpExposesOnlyMinimalHealth() throws Exception {
        try (var ignored = start(true)) { }
        try (var context = new SpringApplicationBuilder(ControlPlaneApplication.class)
                .web(WebApplicationType.REACTIVE).run(arguments("--server.port=0"))) {
            int port = ((WebServerApplicationContext) context).getWebServer().getPort();
            var client = HttpClient.newHttpClient();
            var response = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/actuator/health")).GET().build(), HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.body()).isEqualTo("{\"status\":\"UP\"}");
            assertNoWorkflowsOrExecution(context);
            for (String path : List.of("/actuator/env", "/jobs", "/process-api/repository/deployments")) {
                response = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET().build(), HttpResponse.BodyHandlers.ofString());
                assertThat(response.statusCode()).isIn(401, 403);
            }
        }
    }

    private static void assertNoWorkflowsOrExecution(ConfigurableApplicationContext context) {
        var jdbc = context.getBean(JdbcTemplate.class);
        for (String table : List.of("workflow_definition", "activity_definition", "workflow_run", "job", "workflow_source_delivery")) {
            assertThat(jdbc.queryForObject("select count(*) from " + table, Integer.class)).as(table).isZero();
        }
        var engine = context.getBean(ProcessEngine.class);
        assertThat(engine.getRepositoryService().createDeploymentQuery().count()).isZero();
        assertThat(engine.getRepositoryService().createProcessDefinitionQuery().count()).isZero();
        assertThat(engine.getRuntimeService().createProcessInstanceQuery().count()).isZero();
        assertThat(engine.getHistoryService().createHistoricProcessInstanceQuery().count()).isZero();
    }
}
