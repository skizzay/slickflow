package ai.slickflow.agent.session.application.port.out;

import java.util.function.Supplier;

public interface TransactionBoundary {
    <T> T required(Supplier<T> action);
}
