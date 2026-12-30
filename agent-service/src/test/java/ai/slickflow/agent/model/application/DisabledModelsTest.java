package ai.slickflow.agent.model.application;

import ai.slickflow.agent.model.ModelFixtures;
import ai.slickflow.agent.model.domain.InferenceState.Message;
import ai.slickflow.agent.model.domain.InferenceState.Request;
import ai.slickflow.agent.model.domain.InferenceState.Role;
import ai.slickflow.agent.model.domain.ModelFailure;
import ai.slickflow.agent.model.domain.ModelFailure.Code;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

class DisabledModelsTest {
    @Test
    void disabledRegistryRejectsEveryModelOperationWithoutAnAlternative() {
        // Arrange
        var models = new DisabledModels();
        var fixture = ModelFixtures.profile();
        var request = new Request(List.of(new Message(Role.USER, "test prompt")), List.of(), false);
        List<Runnable> operations = List.of(models::importProfiles, () -> models.resolve(fixture.id()),
                () -> models.complete(fixture.id(), request),
                () -> models.completePinned(fixture.id(), fixture.fingerprint(), request),
                () -> models.qualify(fixture.id()));

        // Act
        var failures = operations.stream().map(operation -> catchThrowable(operation::run)).toList();

        // Assert
        assertThat(failures).hasSize(5).allSatisfy(failure ->
                assertThat(failure).isInstanceOfSatisfying(ModelFailure.class, disabled ->
                        assertThat(disabled.code()).isEqualTo(Code.DISABLED)));
    }
}
