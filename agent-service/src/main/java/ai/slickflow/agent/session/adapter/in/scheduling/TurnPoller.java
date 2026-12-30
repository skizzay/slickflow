package ai.slickflow.agent.session.adapter.in.scheduling;

import ai.slickflow.agent.session.application.port.in.DispatchTurns;
import ai.slickflow.agent.session.domain.AgentState.Conflict;
import ai.slickflow.agent.session.domain.AgentState.Unavailable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

public final class TurnPoller {
    private static final Logger LOG = LoggerFactory.getLogger(TurnPoller.class);
    private final DispatchTurns turns;

    public TurnPoller(DispatchTurns turns) { this.turns = turns; }

    @Scheduled(fixedDelay = 1000)
    public void poll() {
        try {
            turns.dispatchOnce();
        } catch (Conflict | Unavailable failure) {
            LOG.warn("Agent dispatch deferred after a state or storage conflict");
        }
    }
}
