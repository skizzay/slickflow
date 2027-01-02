package ai.slickflow.agent.session.application.port.out;

import ai.slickflow.agent.session.domain.TurnExecution.Claim;
import ai.slickflow.agent.session.domain.TurnExecution.Context;
import ai.slickflow.agent.session.domain.TurnExecution.Failure;
import ai.slickflow.agent.session.domain.TurnExecution.Intent;
import ai.slickflow.agent.session.domain.TurnExecution.Output;
import java.util.Optional;
import java.util.UUID;

public interface TurnStore {
    Optional<Claim> claim(UUID owner);
    Context context(Claim claim);
    boolean prepare(Claim claim, Intent intent);
    void succeed(Claim claim, Intent intent, Output output);
    void fail(Claim claim, Failure reason);
}
