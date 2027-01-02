package ai.slickflow.agent.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

class AgentDatabaseSchemaTest {
    @Test
    void acceptsDedicatedAgentSchema() {
        // Arrange
        var url = "jdbc:postgresql://fixture/isolated?currentSchema=agent";

        // Act
        var schema = AgentDatabaseSchema.fromJdbcUrl(url);

        // Assert
        assertThat(schema.name()).isEqualTo("agent");
    }

    @ParameterizedTest
    @ValueSource(strings = {"public", "slickflow", "flowable", "pg_catalog", "information_schema",
            "agent,public", "Agent", "agent;drop"})
    void rejectsSharedOrInvalidSchema(String name) {
        // Arrange
        var url = "jdbc:postgresql://fixture/isolated?currentSchema=" + name;

        // Act
        var failure = catchThrowable(() -> AgentDatabaseSchema.fromJdbcUrl(url));

        // Assert
        assertThat(failure).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"jdbc:postgresql://fixture/isolated", "jdbc:h2:mem:fixture",
            "jdbc:postgresql://fixture/isolated?currentSchema=agent&currentSchema=other",
            "jdbc:postgresql://fixture/isolated?currentSchema=agent&current%53chema=other"})
    void requiresExactlyOnePostgreSqlSchemaSetting(String url) {
        // Arrange: the parameter supplies the candidate JDBC URL.

        // Act
        var failure = catchThrowable(() -> AgentDatabaseSchema.fromJdbcUrl(url));

        // Assert
        assertThat(failure).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 9, Integer.MAX_VALUE})
    void refusesUnboundedOrEmptyPoolsBeforeConnecting(int size) {
        // Arrange
        var configuration = new AgentDatabaseConfiguration();
        var schema = new AgentDatabaseSchema("agent");

        // Act
        var failure = catchThrowable(() -> configuration.dataSource(schema,
                "jdbc:postgresql://fixture/isolated?currentSchema=agent", "fixture", "fixture", size));

        // Assert
        assertThat(failure).isInstanceOf(IllegalArgumentException.class);
    }
}
