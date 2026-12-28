package ai.slickflow.agent.session.application;

import ai.slickflow.agent.session.application.port.out.AgentStore;
import ai.slickflow.agent.session.application.port.out.TransactionBoundary;
import ai.slickflow.agent.session.domain.AgentState.Session;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AgentSessionServiceTest {
    @Mock
    private AgentStore store;
    @Mock
    private TransactionBoundary transactions;
    @InjectMocks
    private AgentSessionService service;

    @ParameterizedTest
    @CsvSource({"OPEN,1,1", "OPEN,0,2", "ARCHIVED,0,1"})
    void rejectsNonemptyOrArchivedNewSessionBeforeOpeningTransaction(String status, long version, long sequence) {
        // Arrange
        var session = new Session(UUID.randomUUID(), UUID.randomUUID(), "issuer", "subject", "title",
                status, version, sequence);

        // Act
        var failure = catchThrowable(() -> service.create(session));

        // Assert
        assertThat(failure).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(store, transactions);
    }

    @ParameterizedTest
    @CsvSource({"-1,10", "0,101", "0,0"})
    void rejectsInvalidPagesBeforeStorage(long after, int limit) {
        // Arrange
        var id = UUID.randomUUID();

        // Act
        var failure = catchThrowable(() -> service.events(id, after, limit));

        // Assert
        assertThat(failure).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(store, transactions);
    }

    @Test
    void readsBoundedPageInsideRequiredTransaction() {
        // Arrange
        var id = UUID.randomUUID();
        when(transactions.required(any())).thenAnswer(invocation -> {
            Supplier<?> action = invocation.getArgument(0);
            return action.get();
        });
        when(store.events(id, 0, 100)).thenReturn(List.of());

        // Act
        var events = service.events(id, 0, 100);

        // Assert
        assertThat(events).isEmpty();
        verify(transactions).required(any());
        verify(store).events(id, 0, 100);
    }

    @Test
    void createsOpenEmptySessionInsideRequiredTransaction() {
        // Arrange
        var session = new Session(UUID.randomUUID(), UUID.randomUUID(), "issuer", "subject", "title", "OPEN", 0, 1);
        when(transactions.required(any())).thenAnswer(invocation -> {
            Supplier<?> action = invocation.getArgument(0);
            return action.get();
        });

        // Act
        service.create(session);

        // Assert
        verify(transactions).required(any());
        verify(store).create(session);
    }
}
