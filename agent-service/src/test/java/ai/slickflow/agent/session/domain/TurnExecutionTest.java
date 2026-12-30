package ai.slickflow.agent.session.domain;

import ai.slickflow.agent.session.domain.TurnExecution.Context;
import ai.slickflow.agent.session.domain.TurnExecution.Intent;
import ai.slickflow.agent.session.domain.TurnExecution.Message;
import ai.slickflow.agent.session.domain.TurnExecution.Output;
import ai.slickflow.agent.session.domain.TurnExecution.PriorTurn;
import ai.slickflow.agent.session.domain.TurnExecution.Profile;
import ai.slickflow.agent.session.domain.TurnExecution.Role;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TurnExecutionTest {
    @Test
    void preparedMessagesAreSnapshottedAndExcludedFromDiagnosticStrings() {
        // Arrange
        var message = new Message(Role.USER, "synthetic prompt");
        var prior = new PriorTurn("synthetic previous prompt", "synthetic previous reply");
        var context = new Context(message.content(), List.of(prior));
        var output = new Output("synthetic result", 4, 2, false);
        var messages = new ArrayList<>(List.of(message));
        var profile = new Profile(UUID.randomUUID(), "a".repeat(64), 4096, 128, 1000);

        // Act
        var intent = new Intent(UUID.randomUUID(), profile, messages, Instant.now().plusSeconds(60));
        messages.clear();
        var diagnostics = List.of(message, prior, context, output, intent).stream().map(Object::toString).toList();

        // Assert
        assertThat(intent.messages()).containsExactly(message);
        assertThat(diagnostics).allSatisfy(text -> assertThat(text).contains("redacted").doesNotContain("synthetic"));
    }
}
