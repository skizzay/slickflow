package ai.slickflow.agent.config;

import ai.slickflow.agent.model.adapter.out.registry.TrustedYamlRegistry;
import ai.slickflow.agent.model.application.DisabledModels;
import ai.slickflow.agent.model.application.port.in.Models;
import ai.slickflow.agent.model.domain.ModelFailure;
import ai.slickflow.agent.model.domain.ModelFailure.Code;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

class ModelConfigurationTest {
    @Test
    void modelsRemainDisabledWithoutReadingARegistryOrConstructingNetworkAdapters() {
        // Arrange
        var runner = new ApplicationContextRunner().withUserConfiguration(ModelConfiguration.class)
                .withPropertyValues("slickflow.agent.models.registry-path=/must-not-read/absent-registry.yaml");

        // Act
        runner.run(context -> {
            var models = context.getBean(Models.class);
            var failure = catchThrowable(() -> models.resolve(UUID.randomUUID()));

            // Assert
            assertThat(context).hasSingleBean(Models.class).doesNotHaveBean(TrustedYamlRegistry.class);
            assertThat(models).isInstanceOf(DisabledModels.class);
            assertThat(failure).isInstanceOf(ModelFailure.class);
            assertThat(((ModelFailure) failure).code()).isEqualTo(Code.DISABLED);
        });
    }
}
