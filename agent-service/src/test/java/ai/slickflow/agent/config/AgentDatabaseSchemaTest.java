package ai.slickflow.agent.config;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AgentDatabaseSchemaTest {
    @Test
    void requiresExactlyOneDedicatedAgentSchema() {
        assertThat(AgentDatabaseSchema.fromJdbcUrl("jdbc:postgresql://fixture/isolated?currentSchema=agent").name())
                .isEqualTo("agent");
        for (String schema : List.of("public", "slickflow", "flowable", "pg_catalog", "information_schema", "agent,public", "Agent", "agent;drop")) {
            assertThatThrownBy(() -> AgentDatabaseSchema.fromJdbcUrl("jdbc:postgresql://fixture/isolated?currentSchema=" + schema))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        for (String url : List.of("jdbc:postgresql://fixture/isolated", "jdbc:h2:mem:fixture",
                "jdbc:postgresql://fixture/isolated?currentSchema=agent&currentSchema=other",
                "jdbc:postgresql://fixture/isolated?currentSchema=agent&current%53chema=other")) {
            assertThatThrownBy(() -> AgentDatabaseSchema.fromJdbcUrl(url)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void refusesUnboundedOrEmptyPoolsBeforeConnecting() {
        var configuration = new AgentDatabaseConfiguration();
        for (int size : List.of(0, 9, Integer.MAX_VALUE)) {
            assertThatThrownBy(() -> configuration.dataSource(new AgentDatabaseSchema("agent"),
                    "jdbc:postgresql://fixture/isolated?currentSchema=agent", "fixture", "fixture", size))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
