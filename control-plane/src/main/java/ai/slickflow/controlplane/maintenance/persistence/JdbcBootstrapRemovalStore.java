package ai.slickflow.controlplane.maintenance.persistence;

import ai.slickflow.controlplane.maintenance.BootstrapRemoval;
import ai.slickflow.controlplane.maintenance.BootstrapRemoval.Plan;
import ai.slickflow.controlplane.maintenance.BootstrapRemoval.Snapshot;
import ai.slickflow.controlplane.maintenance.BootstrapRemoval.State;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.function.Consumer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import static ai.slickflow.controlplane.maintenance.BootstrapRemoval.require;

/** PostgreSQL checks for the exact dedicated V1 and Flowable 8 retirement scope. */
public final class JdbcBootstrapRemovalStore implements BootstrapRemoval.Store {
    private static final List<String> DOMAIN_TABLES = List.of(
            "activity_definition", "epic", "flyway_schema_history", "job", "job_attempt", "lifecycle_transition",
            "manual_plan_approval", "repository", "story", "webhook_event", "webhook_inbox", "worker",
            "workflow_definition", "workflow_run", "workflow_source_delivery");
    private static final List<String> ENGINE_TABLES = List.of(
            "act_evt_log", "act_ge_bytearray", "act_ge_property", "act_hi_actinst", "act_hi_attachment",
            "act_hi_comment", "act_hi_detail", "act_hi_entitylink", "act_hi_identitylink", "act_hi_procinst",
            "act_hi_taskinst", "act_hi_tsk_log", "act_hi_varinst", "act_procdef_info", "act_re_deployment",
            "act_re_model", "act_re_procdef", "act_ru_actinst", "act_ru_deadletter_job", "act_ru_entitylink",
            "act_ru_event_subscr", "act_ru_execution", "act_ru_external_job", "act_ru_history_job",
            "act_ru_identitylink", "act_ru_job", "act_ru_suspended_job", "act_ru_task", "act_ru_timer_job",
            "act_ru_variable", "flw_ru_batch", "flw_ru_batch_part");
    private static final List<String> DEPLOYMENT_TABLES = List.of("act_re_deployment", "act_re_procdef", "act_ge_bytearray");
    private static final List<String> DOMAIN_WITHOUT_WORK = List.of(
            "activity_definition", "job", "job_attempt", "manual_plan_approval", "workflow_run", "workflow_source_delivery");

    private final JdbcTemplate jdbc;
    private final Consumer<String> nonCascadingDelete;

    public JdbcBootstrapRemovalStore(JdbcTemplate jdbc, Consumer<String> nonCascadingDelete) {
        this.jdbc = jdbc;
        this.nonCascadingDelete = nonCascadingDelete;
    }

    @Override
    public Snapshot inspect(Plan plan, boolean lockWrites) {
        jdbc.execute("set local search_path = pg_catalog");
        jdbc.execute("set local lock_timeout = '1s'");
        jdbc.execute("set local statement_timeout = '10s'");
        jdbc.execute("set local time zone 'UTC'");
        var domain = plan.domainSchema();
        var engine = plan.engineSchema();
        verifyTableSet(domain, DOMAIN_TABLES);
        verifyTableSet(engine, ENGINE_TABLES);
        if (lockWrites) {
            lockTables(domain, DOMAIN_TABLES);
            lockTables(engine, ENGINE_TABLES);
        }
        verifyCompatibility(plan);
        verifyIsolation(domain, engine);
        for (var table : DOMAIN_WITHOUT_WORK) require(rowCount(domain, table) == 0);
        for (var table : ENGINE_TABLES) {
            if (!DEPLOYMENT_TABLES.contains(table) && !table.equals("act_ge_property")) require(rowCount(engine, table) == 0);
        }
        long registrations = rowCount(domain, "workflow_definition");
        for (var table : DEPLOYMENT_TABLES) require(rowCount(engine, table) == registrations);
        require(registrations <= 1);
        if (registrations == 1) verifyOriginal(plan);
        return new Snapshot(registrations == 1 ? State.ORIGINAL : State.TARGET, preservationFingerprint(domain, engine));
    }

    private void verifyTableSet(String schema, List<String> expected) {
        var actual = jdbc.queryForList("""
                select c.relname from pg_class c join pg_namespace n on n.oid = c.relnamespace
                where n.nspname = ? and c.relkind in ('r','p','f','v','m')
                  and c.relkind = 'r' and not c.relispartition and not c.relrowsecurity
                order by c.relname collate "C"
                """, String.class, schema);
        require(actual.equals(expected));
        require(count("""
                select count(*) from pg_class c join pg_namespace n on n.oid = c.relnamespace
                where n.nspname = ? and c.relkind in ('r','p','f','v','m')
                """, schema) == expected.size());
    }

    private void lockTables(String schema, List<String> tables) {
        // Both schema identifiers and all table names have already been constrained.
        var names = tables.stream().map(table -> qualified(schema, table)).toList();
        jdbc.execute("lock table " + String.join(", ", names) + " in share row exclusive mode");
    }

    private void verifyCompatibility(Plan plan) {
        require(plan.database().equals(jdbc.queryForObject("select current_database()", String.class)));
        require(plan.postgresqlVersion() == jdbc.queryForObject(
                "select current_setting('server_version_num')::integer", Integer.class));
        var migrations = qualified(plan.domainSchema(), "flyway_schema_history");
        require(count("select count(*) from " + migrations + " where not success or version is not null") == 1);
        require(count("select count(*) from " + migrations + " where success and version = '1' and checksum = ?",
                plan.flywayV1Checksum()) == 1);
        require(count("select count(*) from " + qualified(plan.engineSchema(), "act_ge_property")
                + " where name_ = 'schema.version' and value_ = ?", plan.flowableSchemaVersion()) == 1);
    }

    private void verifyIsolation(String domain, String engine) {
        require("origin".equals(jdbc.queryForObject("show session_replication_role", String.class)));
        require(count("""
                select count(*) from pg_trigger t join pg_class c on c.oid = t.tgrelid
                join pg_namespace n on n.oid = c.relnamespace
                where n.nspname in (?, ?) and not t.tgisinternal
                """, domain, engine) == 0);
        require(count("""
                select count(*) from pg_rewrite r join pg_class c on c.oid = r.ev_class
                join pg_namespace n on n.oid = c.relnamespace where n.nspname in (?, ?)
                """, domain, engine) == 0);
        require(count("""
                select count(*) from pg_inherits i join pg_class p on p.oid = i.inhparent
                join pg_class c on c.oid = i.inhrelid
                join pg_namespace pn on pn.oid = p.relnamespace
                join pg_namespace cn on cn.oid = c.relnamespace
                where pn.nspname in (?, ?) or cn.nspname in (?, ?)
                """, domain, engine, domain, engine) == 0);
        require(count("""
                select count(*) from pg_constraint f join pg_class c on c.oid = f.conrelid
                join pg_class p on p.oid = f.confrelid
                join pg_namespace cn on cn.oid = c.relnamespace
                join pg_namespace pn on pn.oid = p.relnamespace
                where f.contype = 'f' and pn.nspname in (?, ?) and cn.nspname not in (?, ?)
                """, domain, engine, domain, engine) == 0);
    }

    private void verifyOriginal(Plan plan) {
        var engine = plan.engineSchema();
        require(count("select count(*) from " + qualified(plan.domainSchema(), "workflow_definition") + """
                 where workflow_key = ? and registry_version = ? and definition_id = ? and content_sha256 = ?
                """, BootstrapRemoval.KEY, BootstrapRemoval.VERSION, plan.definitionId(), plan.contentSha256()) == 1);
        require(count("select count(*) from " + qualified(engine, "act_re_deployment") + """
                 where id_ = ? and name_ = ? and coalesce(tenant_id_, '') = ''
                """, plan.deploymentId(), BootstrapRemoval.DEPLOYMENT_NAME) == 1);
        require(count("select count(*) from " + qualified(engine, "act_re_procdef") + """
                 where id_ = ? and deployment_id_ = ? and key_ = ? and version_ = ?
                   and resource_name_ = ? and suspension_state_ = 1 and coalesce(tenant_id_, '') = ''
                """, plan.definitionId(), plan.deploymentId(), BootstrapRemoval.KEY, BootstrapRemoval.VERSION,
                BootstrapRemoval.RESOURCE_NAME) == 1);
        // PostgreSQL supplies sha256(bytea) in pg_catalog; no extension is needed.
        require(count("select count(*) from " + qualified(engine, "act_ge_bytearray") + """
                 where id_ = ? and deployment_id_ = ? and name_ = ? and generated_ is false
                   and encode(sha256(bytes_), 'hex') = ?
                """, plan.resourceId(), plan.deploymentId(), BootstrapRemoval.RESOURCE_NAME, plan.contentSha256()) == 1);
    }

    private String preservationFingerprint(String domain, String engine) {
        var digest = sha256();
        fingerprintRows(digest, domain, DOMAIN_TABLES, List.of("workflow_definition"));
        fingerprintRows(digest, engine, ENGINE_TABLES, DEPLOYMENT_TABLES);
        hashQuery(digest, """
                select jsonb_build_array(nspname, nspowner, nspacl)::text as grant_entry
                from pg_namespace where nspname in (?, ?) order by 1
                """, domain, engine);
        hashQuery(digest, """
                select jsonb_build_array(n.nspname, c.relname, c.relkind, c.relowner, c.relacl)::text as grant_entry
                from pg_class c join pg_namespace n on n.oid = c.relnamespace
                where n.nspname in (?, ?) order by 1
                """, domain, engine);
        hashQuery(digest, """
                select jsonb_build_array(n.nspname, c.relname, a.attname, a.attacl)::text as grant_entry
                from pg_attribute a join pg_class c on c.oid = a.attrelid
                join pg_namespace n on n.oid = c.relnamespace
                where n.nspname in (?, ?) and a.attnum > 0 and not a.attisdropped order by 1
                """, domain, engine);
        hashQuery(digest, """
                select jsonb_build_array(n.nspname, a.defaclrole, a.defaclobjtype, a.defaclacl)::text as grant_entry
                from pg_default_acl a left join pg_namespace n on n.oid = a.defaclnamespace
                where a.defaclnamespace = 0 or n.nspname in (?, ?) order by 1
                """, domain, engine);
        return "sha256:" + HexFormat.of().formatHex(digest.digest());
    }

    private void fingerprintRows(MessageDigest digest, String schema, List<String> tables, List<String> removed) {
        for (var table : tables) {
            if (removed.contains(table)) continue;
            var relation = qualified(schema, table);
            hashLine(digest, relation);
            hashQuery(digest, "select encode(sha256(convert_to(to_jsonb(row_data)::text, 'UTF8')), 'hex') "
                    + "as row_hash from " + relation + " row_data order by 1");
        }
    }

    private void hashQuery(MessageDigest digest, String sql, Object... args) {
        var append = (RowCallbackHandler) row -> hashLine(digest, row.getString(1));
        jdbc.query(sql, append, args);
    }

    private static void hashLine(MessageDigest digest, String value) {
        digest.update(value.getBytes(StandardCharsets.UTF_8));
        digest.update((byte) '\n');
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 is unavailable", error);
        }
    }

    private long rowCount(String schema, String table) {
        return count("select count(*) from " + qualified(schema, table));
    }

    private long count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }

    private static String qualified(String schema, String table) {
        return "\"" + schema + "\".\"" + table + "\"";
    }

    @Override
    public void deleteDeployment(String deploymentId) {
        nonCascadingDelete.accept(deploymentId);
    }

    @Override
    public void deleteRegistration(Plan plan) {
        var deleted = jdbc.update("delete from " + qualified(plan.domainSchema(), "workflow_definition") + """
                 where workflow_key = ? and registry_version = ? and definition_id = ? and content_sha256 = ?
                """, BootstrapRemoval.KEY, BootstrapRemoval.VERSION, plan.definitionId(), plan.contentSha256());
        require(deleted == 1);
    }
}
