package ai.slickflow.agent.session.adapter.out.model;

import ai.slickflow.agent.model.ModelFixtures;
import ai.slickflow.agent.model.application.port.in.Models;
import ai.slickflow.agent.model.domain.InferenceState.Completion;
import ai.slickflow.agent.model.domain.InferenceState.Request;
import ai.slickflow.agent.model.domain.InferenceState.Role;
import ai.slickflow.agent.model.domain.InferenceState.Usage;
import ai.slickflow.agent.model.domain.ModelFailure;
import ai.slickflow.agent.model.domain.ModelFailure.Code;
import ai.slickflow.agent.session.domain.TurnExecution;
import ai.slickflow.agent.session.domain.TurnExecution.Failure;
import ai.slickflow.agent.session.domain.TurnExecution.Intent;
import ai.slickflow.agent.session.domain.TurnExecution.Message;
import ai.slickflow.agent.session.domain.TurnExecution.Profile;
import ai.slickflow.agent.session.domain.TurnExecution.Rejected;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ModelsTurnInferenceTest {
    @Mock Models models;
    @InjectMocks ModelsTurnInference inference;
    @Captor ArgumentCaptor<Request> request;
    private final UUID modelId = UUID.randomUUID();
    private final Profile pin = new Profile(modelId, "a".repeat(64), 4096, 128, 1000);
    private final Intent intent = new Intent(UUID.randomUUID(), pin,
            List.of(new Message(TurnExecution.Role.USER, "test prompt")), Instant.now().plusSeconds(60));

    @Test
    void unavailableProfileReturnsASanitizedFailure() {
        // Arrange
        var profile = ModelFixtures.profile();
        when(models.resolve(profile.id())).thenThrow(new ModelFailure(Code.NOT_FOUND));

        // Act
        var failure = catchThrowable(() -> inference.resolve(profile.id()));

        // Assert
        assertThat(failure).isInstanceOfSatisfying(Rejected.class, rejected ->
                assertThat(rejected.reason()).isEqualTo(Failure.MODEL_UNAVAILABLE));
        assertThat(failure).hasNoCause();
    }

    @Test
    void pinnedCallForwardsTheDeadlineAndMessageWithoutOfferingTools() {
        // Arrange
        long deadline = System.nanoTime() + 1_000_000_000;
        when(models.completePinned(eq(modelId), eq(pin.fingerprint()), any()))
                .thenReturn(new Completion("answer", List.of(), new Usage(8, 2)));

        // Act
        var output = inference.complete(intent, deadline);

        // Assert
        verify(models).completePinned(eq(modelId), eq(pin.fingerprint()), request.capture());
        assertThat(request.getValue().deadlineNanos()).hasValue(deadline);
        assertThat(request.getValue().messages()).singleElement().satisfies(message -> {
            assertThat(message.role()).isEqualTo(Role.USER);
            assertThat(message.content()).isEqualTo("test prompt");
        });
        assertThat(request.getValue().tools()).isEmpty();
        assertThat(request.getValue().jsonObject()).isFalse();
        assertThat(output).isEqualTo(new TurnExecution.Output("answer", 8, 2, false));
    }

    @ParameterizedTest
    @MethodSource("providerFailures")
    void distinguishesFailuresThatRetainAdmissionFromSafeRejections(Code code, Failure expected) {
        // Arrange
        when(models.completePinned(eq(modelId), eq(pin.fingerprint()), any())).thenThrow(new ModelFailure(code));

        // Act
        var failure = catchThrowable(() -> inference.complete(intent, System.nanoTime()));

        // Assert
        assertThat(failure).isInstanceOfSatisfying(Rejected.class, rejected ->
                assertThat(rejected.reason()).isEqualTo(expected));
        assertThat(failure).hasNoCause();
    }

    private static Stream<Arguments> providerFailures() {
        return Stream.of(
                Arguments.of(Code.TIMEOUT, Failure.INFERENCE_UNCERTAIN),
                Arguments.of(Code.UNAVAILABLE, Failure.INFERENCE_UNCERTAIN),
                Arguments.of(Code.RESPONSE_LIMIT, Failure.INFERENCE_UNCERTAIN),
                Arguments.of(Code.DEADLINE, Failure.WALL_TIME_BUDGET),
                Arguments.of(Code.TOKEN_LIMIT, Failure.TOKEN_BUDGET),
                Arguments.of(Code.INVALID_REQUEST, Failure.INPUT_BUDGET),
                Arguments.of(Code.MALFORMED_OUTPUT, Failure.INVALID_OUTPUT),
                Arguments.of(Code.PREFLIGHT_UNAVAILABLE, Failure.MODEL_UNAVAILABLE));
    }
}
