package ai.slickflow.agent.config;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class AgentDatabaseConfiguration {
    @Bean
    AgentDatabaseSchema agentDatabaseSchema(@Value("${slickflow.agent.database.url}") String url) {
        return AgentDatabaseSchema.fromJdbcUrl(url);
    }

    @Bean(destroyMethod = "close")
    HikariDataSource dataSource(AgentDatabaseSchema schema,
            @Value("${slickflow.agent.database.url}") String url,
            @Value("${slickflow.agent.database.username}") String username,
            @Value("${slickflow.agent.database.password}") String password,
            @Value("${slickflow.agent.database.maximum-pool-size:4}") int maximumPoolSize) {
        if (maximumPoolSize < 1 || maximumPoolSize > 8) {
            throw new IllegalArgumentException("Agent pool size must be between 1 and 8");
        }
        var configuration = new HikariConfig();
        configuration.setJdbcUrl(url);
        configuration.setUsername(username);
        configuration.setPassword(password);
        configuration.setSchema(schema.name());
        configuration.setMaximumPoolSize(maximumPoolSize);
        configuration.setMinimumIdle(0);
        configuration.setConnectionTimeout(5_000);
        configuration.setPoolName("agent-database");
        return new HikariDataSource(configuration);
    }

    @Bean
    InitializingBean validateAgentDatabase(DataSource source, AgentDatabaseSchema schema) {
        return () -> {
            AgentDatabasePrivileges.validateRuntime(source, schema);
            schema.flyway(source).validate();
        };
    }
}
