package ai.slickflow.agent.config;

import ai.slickflow.agent.artifact.adapter.out.JacksonSnapshotCodec;
import ai.slickflow.agent.artifact.adapter.out.JdbcArtifactCatalog;
import ai.slickflow.agent.artifact.adapter.out.LocalArtifactBytes;
import ai.slickflow.agent.artifact.adapter.out.LocalWorkspaceFiles;
import ai.slickflow.agent.artifact.application.ArtifactService;
import ai.slickflow.agent.artifact.application.port.in.VerifyWorkspace;
import ai.slickflow.agent.artifact.domain.ArtifactState;
import ai.slickflow.agent.artifact.domain.ArtifactState.Failure;
import ai.slickflow.agent.session.adapter.out.persistence.JdbcAgentTransactions;
import ai.slickflow.agent.session.application.port.out.WorkspaceReadiness;
import ai.slickflow.agent.session.domain.AgentState.Unavailable;
import ai.slickflow.agent.session.domain.ApiFailure;
import ai.slickflow.agent.session.domain.ApiFailure.Code;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration(proxyBeanMethods = false)
public class ArtifactConfiguration {
    @Bean
    ArtifactService agentArtifacts(JdbcTemplate jdbc, PlatformTransactionManager transactions,
            @Value("${slickflow.agent.artifacts.directory:}") String directory) {
        Path root = directory.isBlank() ? null : Path.of(directory).toAbsolutePath().normalize();
        return new ArtifactService(new JdbcArtifactCatalog(jdbc), new LocalArtifactBytes(root),
                new JacksonSnapshotCodec(), new LocalWorkspaceFiles(root), new JdbcAgentTransactions(transactions));
    }

    @Bean
    WorkspaceReadiness agentWorkspaceReadiness(VerifyWorkspace workspaces) {
        return runId -> {
            try {
                workspaces.verifyIfPinned(runId);
            } catch (Failure failure) {
                var code = failure.code() == ArtifactState.Code.STORAGE_UNAVAILABLE
                        ? Code.STORAGE_UNAVAILABLE : Code.WORKSPACE_UNVERIFIED;
                throw new ApiFailure(code, failure);
            } catch (Unavailable failure) {
                throw new ApiFailure(Code.STORAGE_UNAVAILABLE, failure);
            }
        };
    }
}
