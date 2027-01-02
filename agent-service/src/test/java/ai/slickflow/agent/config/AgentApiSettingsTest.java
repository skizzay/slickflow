package ai.slickflow.agent.config;

import ai.slickflow.agent.config.AgentApiSettings.Binding;
import ai.slickflow.agent.config.AgentApiSettings.Project;
import ai.slickflow.agent.session.domain.ApiState.Kind;
import ai.slickflow.agent.session.domain.ApiState.Permission;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

class AgentApiSettingsTest {
    @ParameterizedTest
    @ValueSource(strings = {"issuer", "audience", "keys", "grants", "body"})
    void enabledApiRequiresCompleteTrustedIdentityAndLimits(String missing) {
        // Arrange
        var grants = grants();

        // Act
        var failure = catchThrowable(() -> new AgentApiSettings(true,
                missing.equals("issuer") ? "" : "https://issuer.invalid", missing.equals("audience") ? "" : "agent",
                missing.equals("keys") ? "" : "https://issuer.invalid/jwks", false,
                missing.equals("body") ? 65537 : 65536, missing.equals("grants") ? List.of() : grants));

        // Assert
        assertThat(failure).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://issuer.invalid/jwks", "http://127.0.0.1:1234/jwks", "https://user:pass@issuer.invalid/jwks",
            "https://issuer.invalid/jwks?token=unsafe", "https://issuer.invalid/jwks#fragment"})
    void signingKeyLocationUsesHttpsWithoutEmbeddedCredentials(String uri) {
        // Arrange
        var grants = grants();

        // Act
        var failure = catchThrowable(() -> new AgentApiSettings(true, "https://issuer.invalid", "agent", uri, false, 65536, grants));

        // Assert
        assertThat(failure).isInstanceOf(IllegalArgumentException.class);
        assertThat(failure.getMessage()).doesNotContain(uri);
    }

    @Test
    void explicitDevelopmentOptInAllowsOnlyLiteralLoopbackHttpKeys() {
        // Arrange
        var bindings = grants();

        // Act
        var accepted = new AgentApiSettings(true, "https://issuer.invalid", "agent", "http://127.0.0.1:1234/jwks", true, 65536, bindings);
        var rejected = catchThrowable(() -> new AgentApiSettings(true, "https://issuer.invalid", "agent", "http://localhost:1234/jwks", true, 65536, bindings));

        // Assert
        assertThat(accepted.policy()).isNotNull();
        assertThat(rejected).isInstanceOf(IllegalArgumentException.class);
    }

    private List<Binding> grants() {
        return List.of(new Binding("owner", Kind.USER, Set.of(Permission.SESSION_READ),
                List.of(new Project(UUID.randomUUID(), Set.of()))));
    }
}
