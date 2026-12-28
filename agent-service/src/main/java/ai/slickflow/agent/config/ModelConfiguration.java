package ai.slickflow.agent.config;

import ai.slickflow.agent.model.adapter.out.inference.HttpInferenceGateway;
import ai.slickflow.agent.model.adapter.out.persistence.JdbcProfileStore;
import ai.slickflow.agent.model.adapter.out.registry.TrustedYamlRegistry;
import ai.slickflow.agent.model.adapter.out.security.EnvironmentSecrets;
import ai.slickflow.agent.model.application.DisabledModels;
import ai.slickflow.agent.model.application.ModelService;
import ai.slickflow.agent.model.application.port.in.Models;
import java.nio.file.Path;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.DependsOn;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration(proxyBeanMethods = false)
public class ModelConfiguration {
    @Bean
    @ConditionalOnProperty(name = "slickflow.agent.models.enabled", havingValue = "false", matchIfMissing = true)
    Models disabledModels() { return new DisabledModels(); }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = "slickflow.agent.models.enabled", havingValue = "true")
    static class Enabled {
        @Bean
        TrustedYamlRegistry trustedModelRegistry(@Value("${slickflow.agent.models.registry-path:}") String path,
                @Value("${slickflow.agent.models.allow-http-loopback:false}") boolean allowHttpLoopback) {
            if (path.isBlank()) throw new IllegalArgumentException("An administrator model registry is required");
            return new TrustedYamlRegistry(Path.of(path), allowHttpLoopback);
        }

        @Bean
        Models models(TrustedYamlRegistry registry, JdbcTemplate jdbc, PlatformTransactionManager transactions) {
            registry.profiles().forEach(HttpInferenceGateway::requireSupported);
            var gateway = new HttpInferenceGateway(registry.endpoints(), registry, new EnvironmentSecrets(System::getenv));
            return new ModelService(registry, new JdbcProfileStore(jdbc, transactions), registry, gateway);
        }

        @Bean
        @DependsOn("validateAgentDatabase")
        InitializingBean importModelProfiles(Models models) { return models::importProfiles; }
    }
}
