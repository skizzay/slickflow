package ai.slickflow.agent.artifact;

import ai.slickflow.agent.artifact.adapter.out.JdbcArtifactTransactions;
import ai.slickflow.agent.artifact.domain.ArtifactState.Code;
import ai.slickflow.agent.artifact.domain.ArtifactState.Failure;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.SimpleTransactionStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class JdbcArtifactTransactionsTest {
    @Mock PlatformTransactionManager manager;

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void commitFailureKeepsItsCauseAndClassifiesTheFailure(boolean constraintFailure) {
        // Arrange
        var transaction = new SimpleTransactionStatus();
        when(manager.getTransaction(any())).thenReturn(transaction);
        var cause = constraintFailure ? new DataIntegrityViolationException("fixture constraint")
                : new TransactionSystemException("fixture storage error");
        doThrow(cause).when(manager).commit(transaction);
        var adapter = new JdbcArtifactTransactions(manager);

        // Act
        var failure = catchThrowable(() -> adapter.required(() -> "uncommitted"));

        // Assert
        var expected = constraintFailure ? Code.CONFLICT : Code.STORAGE_UNAVAILABLE;
        assertThat(failure).hasCause(cause).isInstanceOfSatisfying(Failure.class,
                artifact -> assertThat(artifact.code()).isEqualTo(expected));
    }
}
