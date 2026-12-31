package ai.slickflow.agent.session.application.port.out;

import ai.slickflow.agent.session.domain.RunControl.Accepted;
import ai.slickflow.agent.session.domain.RunControl.Command;
import java.util.Optional;

public interface RunCommands {
    Optional<Accepted> replayControl(Command command);
    Accepted control(Command command);
}
