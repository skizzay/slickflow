package ai.slickflow.agent.session.adapter.in.scheduling;

import ai.slickflow.agent.session.application.port.in.DispatchTurns;
import ai.slickflow.agent.session.domain.AgentState.Conflict;
import ai.slickflow.agent.session.domain.AgentState.Unavailable;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;

@Slf4j
public final class TurnPoller {
    private final DispatchTurns turns;

    public TurnPoller(DispatchTurns turns) { this.turns = turns; }

    @Scheduled(fixedDelay = 1000)
    public void poll() {
        try {
            turns.dispatchOnce();
        } catch (Conflict | Unavailable failure) {
            log.warn("Agent dispatch deferred after a state or storage conflict");
        }
    }
}
