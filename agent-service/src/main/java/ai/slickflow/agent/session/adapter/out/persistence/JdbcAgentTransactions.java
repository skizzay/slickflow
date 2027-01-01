package ai.slickflow.agent.session.adapter.out.persistence;

import ai.slickflow.agent.session.application.port.out.TransactionBoundary;
import ai.slickflow.agent.session.domain.AgentState.Conflict;
import ai.slickflow.agent.session.domain.AgentState.Unavailable;
import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

public final class JdbcAgentTransactions implements TransactionBoundary {
    private final TransactionTemplate template;
    public JdbcAgentTransactions(PlatformTransactionManager manager) {
        template = new TransactionTemplate(manager);
    }
    @Override public <T> T required(Supplier<T> action) {
        try {
            return template.execute(ignored -> action.get());
        } catch (DataIntegrityViolationException failure) {
            throw new Conflict(failure);
        } catch (DataAccessException | TransactionException failure) {
            throw new Unavailable(failure);
        }
    }
}
