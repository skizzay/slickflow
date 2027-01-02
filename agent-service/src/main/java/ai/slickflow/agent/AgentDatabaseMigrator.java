package ai.slickflow.agent;

import ai.slickflow.agent.config.AgentDatabasePrivileges;
import ai.slickflow.agent.config.AgentDatabaseSchema;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Explicit schema maintenance entry point; starts no Spring context or HTTP listener. */
public final class AgentDatabaseMigrator {
    private AgentDatabaseMigrator() { }

    public static void main(String[] args) {
        if (args.length != 0) throw new IllegalArgumentException("Agent migration takes configuration only from its environment");
        Map<String, String> environment = System.getenv();
        String url = required(environment, "SLICKFLOW_AGENT_DB_URL");
        var source = new DriverManagerDataSource(url, required(environment, "SLICKFLOW_AGENT_DB_USER"),
                required(environment, "SLICKFLOW_AGENT_DB_PASSWORD"));
        migrate(source, url, required(environment, "SLICKFLOW_AGENT_DB_RUNTIME_ROLE"));
    }

    public static void migrate(DataSource source, String jdbcUrl, String runtimeRole) {
        var schema = AgentDatabaseSchema.fromJdbcUrl(jdbcUrl);
        AgentDatabasePrivileges.validateMigrator(source, schema, runtimeRole);
        schema.flyway(source).migrate();
        AgentDatabasePrivileges.applyRuntimeGrants(source, schema, runtimeRole);
    }

    private static String required(Map<String, String> environment, String name) {
        String value = environment.get(name);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Missing environment variable: " + name);
        return value;
    }
}
