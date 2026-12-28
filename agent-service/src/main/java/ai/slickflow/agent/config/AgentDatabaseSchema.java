package ai.slickflow.agent.config;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.postgresql.Driver;

public record AgentDatabaseSchema(String name) {
    public AgentDatabaseSchema {
        if (name == null || !name.matches("[a-z][a-z0-9_]{0,62}")
                || name.startsWith("pg_") || name.equals("information_schema")
                || name.equals("public") || name.equals("slickflow") || name.equals("flowable")) {
            throw new IllegalArgumentException("A distinct dedicated agent schema is required");
        }
    }

    public static AgentDatabaseSchema fromJdbcUrl(String url) {
        if (url == null) throw new IllegalArgumentException("A PostgreSQL JDBC URL is required");
        int queryStart = url.indexOf('?');
        long schemaSettings = queryStart < 0 ? 0 : Arrays.stream(url.substring(queryStart + 1).split("&"))
                .map(parameter -> parameter.split("=", 2)[0])
                .map(key -> URLDecoder.decode(key, StandardCharsets.UTF_8))
                .filter("currentSchema"::equals).count();
        if (schemaSettings != 1) throw new IllegalArgumentException("Exactly one agent schema setting is required");
        var properties = Driver.parseURL(url, null);
        if (properties == null) throw new IllegalArgumentException("A PostgreSQL JDBC URL is required");
        return new AgentDatabaseSchema(properties.getProperty("currentSchema"));
    }

    public Flyway flyway(DataSource source) {
        return Flyway.configure().dataSource(source).schemas(name).defaultSchema(name)
                .locations("classpath:db/agent").cleanDisabled(true).load();
    }
}
