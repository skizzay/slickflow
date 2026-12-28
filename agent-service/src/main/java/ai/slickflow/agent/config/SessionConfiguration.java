package ai.slickflow.agent.config;

import ai.slickflow.agent.session.adapter.out.persistence.JdbcAgentStore;
import ai.slickflow.agent.session.adapter.out.persistence.JdbcAgentTransactions;
import ai.slickflow.agent.session.application.AgentSessionService;
import ai.slickflow.agent.session.application.port.in.AgentSessions;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration(proxyBeanMethods = false)
public class SessionConfiguration {
    @Bean
    AgentSessions agentSessions(JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        return new AgentSessionService(new JdbcAgentStore(jdbc), new JdbcAgentTransactions(transactions));
    }
}
