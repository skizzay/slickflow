package ai.slickflow.agent.model.adapter.out.security;

import ai.slickflow.agent.model.application.port.out.SecretResolver;
import ai.slickflow.agent.model.domain.ModelFailure;
import ai.slickflow.agent.model.domain.ModelFailure.Code;
import java.util.function.Function;

public final class EnvironmentSecrets implements SecretResolver {
    private final Function<String, String> environment;
    public EnvironmentSecrets(Function<String, String> environment) { this.environment = environment; }
    @Override public String resolve(String reference) {
        if ("".equals(reference)) return "";
        if (reference == null || !reference.matches("SLICKFLOW_AGENT_INFERENCE_[A-Z0-9_]{1,64}"))
            throw new ModelFailure(Code.UNAVAILABLE);
        var secret = environment.apply(reference);
        if (secret == null || secret.isBlank() || secret.length() > 2048
                || secret.chars().anyMatch(character -> Character.isWhitespace(character) || Character.isISOControl(character)))
            throw new ModelFailure(Code.UNAVAILABLE);
        return secret;
    }
}
