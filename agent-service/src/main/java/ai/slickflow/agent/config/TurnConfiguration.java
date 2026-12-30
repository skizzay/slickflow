package ai.slickflow.agent.config;

import ai.slickflow.agent.model.application.port.in.Models;
import ai.slickflow.agent.session.adapter.in.scheduling.TurnPoller;
import ai.slickflow.agent.session.adapter.out.model.ModelsTurnInference;
import ai.slickflow.agent.session.adapter.out.persistence.JdbcAgentStore;
import ai.slickflow.agent.session.adapter.out.persistence.JdbcAgentTransactions;
import ai.slickflow.agent.session.application.TurnDispatcher;
import ai.slickflow.agent.session.application.port.in.DispatchTurns;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.DependsOn;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "slickflow.agent.dispatch.enabled", havingValue = "true")
@EnableScheduling
public class TurnConfiguration {
    @Bean
    @DependsOn({"validateAgentDatabase", "importModelProfiles"})
    DispatchTurns dispatchTurns(JdbcTemplate jdbc, PlatformTransactionManager transactions, Models models) {
        return new TurnDispatcher(new JdbcAgentStore(jdbc), new JdbcAgentTransactions(transactions),
                new ModelsTurnInference(models), UUID.randomUUID());
    }

    @Bean
    TurnPoller turnPoller(DispatchTurns turns) { return new TurnPoller(turns); }
}
