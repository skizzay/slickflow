package ai.slickflow.agent.artifact.adapter.out;

import ai.slickflow.agent.artifact.application.port.out.ArtifactTransactions;
import ai.slickflow.agent.artifact.domain.ArtifactState.Code;
import ai.slickflow.agent.artifact.domain.ArtifactState.Failure;
import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

public final class JdbcArtifactTransactions implements ArtifactTransactions {
    private final TransactionTemplate template;

    public JdbcArtifactTransactions(PlatformTransactionManager manager) {
        template = new TransactionTemplate(manager);
    }

    @Override public <T> T required(Supplier<T> action) {
        try {
            return template.execute(ignored -> action.get());
        } catch (DataIntegrityViolationException failure) {
            throw new Failure(Code.CONFLICT, failure);
        } catch (DataAccessException | TransactionException failure) {
            throw new Failure(Code.STORAGE_UNAVAILABLE, failure);
        }
    }
}
