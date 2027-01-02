package ai.slickflow.agent.artifact.application.port.out;

import java.util.function.Supplier;

public interface ArtifactTransactions {
    <T> T required(Supplier<T> action);
}
