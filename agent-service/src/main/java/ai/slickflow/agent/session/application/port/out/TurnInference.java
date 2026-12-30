package ai.slickflow.agent.session.application.port.out;

import ai.slickflow.agent.session.domain.TurnExecution.Intent;
import ai.slickflow.agent.session.domain.TurnExecution.Output;
import ai.slickflow.agent.session.domain.TurnExecution.Profile;
import java.util.UUID;

public interface TurnInference {
    Profile resolve(UUID profileId);
    Output complete(Intent intent, long deadlineNanos);
}
