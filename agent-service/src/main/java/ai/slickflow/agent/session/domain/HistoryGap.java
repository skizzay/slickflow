package ai.slickflow.agent.session.domain;

import lombok.Getter;
import lombok.experimental.Accessors;

@Getter
@Accessors(fluent = true)
public final class HistoryGap extends RuntimeException {
    private final long recoveryAfter;

    public HistoryGap(long recoveryAfter) {
        super("Committed event history has a gap");
        this.recoveryAfter = recoveryAfter;
    }
}
