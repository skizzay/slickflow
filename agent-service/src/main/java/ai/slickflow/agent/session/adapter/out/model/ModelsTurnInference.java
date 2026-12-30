package ai.slickflow.agent.session.adapter.out.model;

import ai.slickflow.agent.model.application.port.in.Models;
import ai.slickflow.agent.model.domain.InferenceState.Message;
import ai.slickflow.agent.model.domain.InferenceState.Request;
import ai.slickflow.agent.model.domain.InferenceState.Role;
import ai.slickflow.agent.model.domain.ModelFailure;
import ai.slickflow.agent.session.application.port.out.TurnInference;
import ai.slickflow.agent.session.domain.TurnExecution.Failure;
import ai.slickflow.agent.session.domain.TurnExecution.Intent;
import ai.slickflow.agent.session.domain.TurnExecution.Output;
import ai.slickflow.agent.session.domain.TurnExecution.Profile;
import ai.slickflow.agent.session.domain.TurnExecution.Rejected;
import java.util.List;
import java.util.OptionalLong;
import java.util.UUID;

public final class ModelsTurnInference implements TurnInference {
    private final Models models;

    public ModelsTurnInference(Models models) { this.models = models; }

    @Override public Profile resolve(UUID profileId) {
        try {
            var profile = models.resolve(profileId);
            var limits = profile.limits();
            return new Profile(profile.id(), profile.fingerprint(), limits.contextTokens(),
                    limits.maxOutputTokens(), limits.timeoutMillis());
        } catch (ModelFailure failure) {
            throw new Rejected(Failure.MODEL_UNAVAILABLE);
        }
    }

    @Override public Output complete(Intent intent, long deadlineNanos) {
        if (!intent.profile().equals(resolve(intent.profile().id()))) throw new Rejected(Failure.MODEL_UNAVAILABLE);
        try {
            var request = new Request(intent.messages().stream()
                    .map(message -> new Message(Role.valueOf(message.role().name()), message.content())).toList(),
                    List.of(), false, OptionalLong.of(deadlineNanos));
            var completion = models.complete(intent.profile().id(), request);
            return new Output(completion.content(), completion.usage().promptTokens(),
                    completion.usage().completionTokens(), !completion.toolCalls().isEmpty());
        } catch (ModelFailure failure) {
            throw new Rejected(switch (failure.code()) {
                case TIMEOUT, UNAVAILABLE, RESPONSE_LIMIT -> Failure.INFERENCE_UNCERTAIN;
                case DEADLINE -> Failure.WALL_TIME_BUDGET;
                case TOKEN_LIMIT -> Failure.TOKEN_BUDGET;
                case INVALID_REQUEST -> Failure.INPUT_BUDGET;
                case MALFORMED_OUTPUT -> Failure.INVALID_OUTPUT;
                default -> Failure.MODEL_UNAVAILABLE;
            });
        }
    }
}
