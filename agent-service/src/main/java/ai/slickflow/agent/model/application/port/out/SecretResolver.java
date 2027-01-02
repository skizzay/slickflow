package ai.slickflow.agent.model.application.port.out;

public interface SecretResolver {
    String resolve(String reference);
}
