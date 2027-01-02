package ai.slickflow.agent.artifact;

import ai.slickflow.agent.artifact.adapter.out.JdbcArtifactCatalog;
import ai.slickflow.agent.artifact.domain.ArtifactState.Key;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class JdbcArtifactCatalogTest {
    @Mock JdbcTemplate jdbc;
    @InjectMocks JdbcArtifactCatalog catalog;

    @Test
    void refusesToAcquireAnArtifactLockOutsideAnImperativeTransaction() {
        // Arrange
        var key = new Key(UUID.randomUUID(), UUID.randomUUID());

        // Act
        var failure = catchThrowable(() -> catalog.lock(key));

        // Assert
        assertThat(failure).isInstanceOf(IllegalStateException.class)
                .hasMessage("Artifact locking requires an imperative transaction");
        verifyNoInteractions(jdbc);
    }
}
