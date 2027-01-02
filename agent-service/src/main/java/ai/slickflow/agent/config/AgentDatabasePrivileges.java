package ai.slickflow.agent.config;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import javax.sql.DataSource;

/** Schema-local grants and fail-closed checks for the distinct runtime identity. */
public final class AgentDatabasePrivileges {
    private static final List<String> MUTABLE = List.of("agent_session", "agent_run", "run_step", "outbox");
    private static final List<String> IMMUTABLE = List.of("artifact", "run_workspace", "model_profile_revision", "session_event", "command_receipt", "context_snapshot");
    private static final List<String> FORBIDDEN = List.of("DELETE", "TRUNCATE", "REFERENCES", "TRIGGER", "MAINTAIN",
            "SELECT WITH GRANT OPTION", "INSERT WITH GRANT OPTION", "UPDATE WITH GRANT OPTION");

    private AgentDatabasePrivileges() { }

    public static void validateMigrator(DataSource source, AgentDatabaseSchema schema, String runtimeRole) {
        identifier(runtimeRole);
        try (var connection = source.getConnection()) {
            requireRuntimeRole(connection, runtimeRole);
            if (query(connection, "select pg_has_role(?::name, current_user::regrole, 'MEMBER')", runtimeRole)) {
                throw new IllegalStateException("Distinct migration and runtime identities are required");
            }
            if (query(connection, "select exists(select 1 from pg_namespace where nspname = ? and nspowner <> current_user::regrole)", schema.name())) {
                throw new IllegalStateException("Agent schema must be owned by the migration identity");
            }
        } catch (SQLException error) {
            throw new IllegalStateException("Agent migration privilege validation failed");
        }
    }

    public static void applyRuntimeGrants(DataSource source, AgentDatabaseSchema schema, String runtimeRole) {
        validateMigrator(source, schema, runtimeRole);
        try (var connection = source.getConnection(); var statement = connection.createStatement()) {
            connection.setAutoCommit(false);
            String prefix = schema.name() + ".";
            statement.execute("revoke all on schema " + schema.name() + " from public");
            statement.execute("revoke all on all tables in schema " + schema.name() + " from public");
            statement.execute("revoke all on all functions in schema " + schema.name() + " from public");
            statement.execute("revoke all on schema " + schema.name() + " from " + runtimeRole);
            statement.execute("revoke all on all tables in schema " + schema.name() + " from " + runtimeRole);
            statement.execute("grant usage on schema " + schema.name() + " to " + runtimeRole);
            for (String table : MUTABLE) {
                statement.execute("grant select, insert, update on " + prefix + table + " to " + runtimeRole);
            }
            for (String table : IMMUTABLE) {
                statement.execute("grant select, insert on " + prefix + table + " to " + runtimeRole);
            }
            statement.execute("grant select, update on " + prefix + "dispatch_admission to " + runtimeRole);
            statement.execute("grant select on " + prefix + "flyway_schema_history to " + runtimeRole);
            statement.execute("grant execute on function " + prefix + "protect_agent_identity() to " + runtimeRole);
            statement.execute("grant execute on function " + prefix + "validate_agent_run_input() to " + runtimeRole);
            validateEffective(connection, schema, runtimeRole);
            connection.commit();
        } catch (SQLException error) {
            throw new IllegalStateException("Agent runtime grants failed (SQLSTATE " + error.getSQLState() + ")");
        }
    }

    public static void validateRuntime(DataSource source, AgentDatabaseSchema schema) {
        try (var connection = source.getConnection(); var statement = connection.createStatement();
             var result = statement.executeQuery("select current_user")) {
            result.next();
            validateEffective(connection, schema, result.getString(1));
        } catch (SQLException error) {
            throw new IllegalStateException("Agent runtime privilege validation failed");
        }
    }

    private static void validateEffective(Connection connection, AgentDatabaseSchema schema, String role) throws SQLException {
        requireRuntimeRole(connection, role);
        if (query(connection, """
                select exists(select 1 from pg_namespace where nspname = ?
                    and (pg_has_role(?::name, nspowner, 'MEMBER') or has_schema_privilege(?::name, oid, 'CREATE')))
                    or has_database_privilege(?::name, current_database(), 'CREATE')
                    or exists(select 1 from pg_class c join pg_namespace n on n.oid = c.relnamespace
                        where n.nspname = ? and pg_has_role(?::name, c.relowner, 'MEMBER'))
                    or exists(select 1 from pg_namespace where nspname = 'public' and has_schema_privilege(?::name, oid, 'CREATE'))
                """, schema.name(), role, role, role, schema.name(), role, role)) {
            throw new IllegalStateException("Agent runtime requires a separate DML-only identity");
        }
        if (query(connection, """
                select exists(select 1 from pg_namespace where nspname in ('slickflow', 'flowable')
                    and has_schema_privilege(?::name, oid, 'USAGE,CREATE'))
                  or exists(select 1 from pg_class c join pg_namespace n on n.oid = c.relnamespace
                    where n.nspname in ('slickflow', 'flowable') and case when c.relkind in ('r','p','v','m','f')
                    then has_table_privilege(?::name, c.oid, 'SELECT,INSERT,UPDATE,DELETE,TRUNCATE,REFERENCES,TRIGGER,MAINTAIN') else false end)
                  or exists(select 1 from pg_class c join pg_namespace n on n.oid = c.relnamespace
                    where n.nspname in ('slickflow', 'flowable') and case when c.relkind = 'S'
                    then has_sequence_privilege(?::name, c.oid, 'USAGE,SELECT,UPDATE') else false end)
                """, role, role, role)) {
            throw new IllegalStateException("Agent runtime cannot access control-plane schemas");
        }
        if (!query(connection, "select has_schema_privilege(?::name, ?::name, 'USAGE')", role, schema.name())) {
            throw new IllegalStateException("Agent runtime schema usage is required");
        }
        for (String table : MUTABLE) validateTable(connection, schema, role, table, true, true);
        for (String table : IMMUTABLE) validateTable(connection, schema, role, table, true, false);
        validateTable(connection, schema, role, "dispatch_admission", false, true);
        validateTable(connection, schema, role, "flyway_schema_history", false, false);
    }

    private static void validateTable(Connection connection, AgentDatabaseSchema schema, String role,
            String table, boolean insert, boolean update) throws SQLException {
        String name = schema.name() + "." + table;
        for (String permission : List.of("SELECT", "INSERT", "UPDATE")) {
            boolean expected = permission.equals("SELECT") || (permission.equals("INSERT") ? insert : update);
            if (query(connection, "select has_table_privilege(?::name, ?::regclass, ?)", role, name, permission) != expected) {
                throw new IllegalStateException("Agent runtime table privileges do not match the bounded contract");
            }
        }
        for (String permission : FORBIDDEN) {
            if (query(connection, "select has_table_privilege(?::name, ?::regclass, ?)", role, name, permission)) {
                throw new IllegalStateException("Agent runtime has excess table privileges");
            }
        }
    }

    private static void requireRuntimeRole(Connection connection, String role) throws SQLException {
        if (!query(connection, """
                select exists(select 1 from pg_roles where rolname = ?)
                   and not exists(select 1 from pg_roles r join pg_roles privileged
                       on pg_has_role(r.oid, privileged.oid, 'MEMBER')
                       where r.rolname = ? and (privileged.rolsuper or privileged.rolcreatedb
                         or privileged.rolcreaterole or privileged.rolreplication or privileged.rolbypassrls
                         or privileged.rolname in ('pg_read_all_data', 'pg_write_all_data',
                           'pg_execute_server_program', 'pg_read_server_files', 'pg_write_server_files',
                           'pg_signal_backend', 'pg_checkpoint', 'pg_maintain')))
                """, role, role)) {
            throw new IllegalStateException("An existing unprivileged agent runtime role is required");
        }
    }

    private static boolean query(Connection connection, String sql, String... values) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < values.length; index++) statement.setString(index + 1, values[index]);
            try (var result = statement.executeQuery()) {
                result.next();
                return result.getBoolean(1);
            }
        }
    }

    private static void identifier(String role) {
        if (role == null || !role.matches("[a-z][a-z0-9_]{0,62}") || role.startsWith("pg_")) {
            throw new IllegalArgumentException("An agent runtime role identifier is required");
        }
    }
}
