package ai.slickflow.agent.session.domain;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class HistoryGapTest {
    @Test
    void retainsWrappedCauseAndKeepsItsOwnMessageStable() {
        // Arrange
        var cause = new IllegalStateException("synthetic history source failure");

        // Act
        var gap = new HistoryGap(12, cause);

        // Assert
        assertThat(gap.recoveryAfter()).isEqualTo(12);
        assertThat(gap).hasCause(cause).hasMessage("Committed event history has a gap");
    }
}
