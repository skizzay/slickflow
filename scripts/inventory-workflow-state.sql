-- Read-only inventory for the dedicated hosted SlickFlow and Flowable schemas.
BEGIN TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL search_path = pg_catalog;
SET LOCAL statement_timeout = '10s';
SET LOCAL lock_timeout = '1s';

-- Flowable stores one root row per instance and additional child execution rows.
-- Definition suspension states are ACTIVE = 1 and SUSPENDED = 2.
WITH engine_definitions AS (
    SELECT count(*) AS total,
           count(*) FILTER (WHERE suspension_state_ = 1) AS active,
           count(*) FILTER (WHERE suspension_state_ = 2) AS suspended
    FROM flowable.act_re_procdef
), registrations AS (
    SELECT count(*) AS total,
           count(*) FILTER (WHERE definition.id_ IS NULL) AS missing_definition
    FROM slickflow.workflow_definition registry
    LEFT JOIN flowable.act_re_procdef definition ON definition.id_ = registry.definition_id
), runs AS (
    SELECT count(*) AS total,
           count(*) FILTER (WHERE definition.id_ IS NULL) AS missing_definition
    FROM slickflow.workflow_run run
    LEFT JOIN flowable.act_re_procdef definition ON definition.id_ = run.process_definition_id
), runtime_instances AS (
    SELECT count(*) AS total,
           count(*) FILTER (WHERE definition.id_ IS NULL) AS missing_definition
    FROM flowable.act_ru_execution execution
    LEFT JOIN flowable.act_re_procdef definition ON definition.id_ = execution.proc_def_id_
    WHERE execution.id_ = execution.proc_inst_id_
), history AS (
    SELECT count(*) AS total,
           count(*) FILTER (WHERE instance.end_time_ IS NOT NULL) AS ended,
           count(*) FILTER (WHERE definition.id_ IS NULL) AS missing_definition
    FROM flowable.act_hi_procinst instance
    LEFT JOIN flowable.act_re_procdef definition ON definition.id_ = instance.proc_def_id_
), migrations AS (
    SELECT count(version) AS versioned_rows,
           count(*) FILTER (WHERE NOT success) AS failed_rows,
           max(checksum) FILTER (WHERE version = '1' AND success) AS v1_checksum
    FROM slickflow.flyway_schema_history
)
SELECT registrations.total AS workflow_registrations,
       (SELECT count(*) FROM slickflow.activity_definition) AS activity_registrations,
       (SELECT count(*) FROM flowable.act_re_deployment) AS engine_deployments,
       engine_definitions.total AS engine_definitions,
       engine_definitions.active AS active_engine_definitions,
       engine_definitions.suspended AS suspended_engine_definitions,
       engine_definitions.total - engine_definitions.active - engine_definitions.suspended AS unknown_definition_state,
       runtime_instances.total AS runtime_instances,
       runs.total AS domain_runs,
       history.total AS historic_instances,
       history.ended AS ended_historic_instances,
       registrations.missing_definition AS registrations_without_definition,
       runs.missing_definition AS runs_without_definition,
       runtime_instances.missing_definition AS runtime_instances_without_definition,
       history.missing_definition AS historic_instances_without_definition,
       (SELECT count(*) FROM slickflow.job) AS jobs,
       (SELECT count(*) FROM slickflow.workflow_source_delivery) AS source_checkpoints,
       (SELECT count(*) FROM slickflow.manual_plan_approval) AS manual_approvals,
       (SELECT count(*) FROM slickflow.webhook_inbox) AS inbox_rows,
       current_setting('server_version_num') AS postgresql_version,
       migrations.versioned_rows AS flyway_versioned_rows,
       migrations.failed_rows AS flyway_failed_rows,
       migrations.v1_checksum AS flyway_v1_checksum,
       (SELECT value_ FROM flowable.act_ge_property
        WHERE name_ = 'schema.version' AND value_ ~ '^[0-9]+([.][0-9]+){1,3}$') AS flowable_schema_version
FROM engine_definitions, registrations, runs, runtime_instances, history, migrations;

ROLLBACK;
