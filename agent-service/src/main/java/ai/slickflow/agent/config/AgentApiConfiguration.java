package ai.slickflow.agent.config;

import ai.slickflow.agent.model.application.port.in.Models;
import ai.slickflow.agent.session.adapter.in.http.ApiErrors;
import ai.slickflow.agent.session.adapter.in.http.ApiJson;
import ai.slickflow.agent.session.adapter.out.model.ModelsModelPins;
import ai.slickflow.agent.session.adapter.out.persistence.JdbcAgentStore;
import ai.slickflow.agent.session.adapter.out.persistence.JdbcTurnStore;
import ai.slickflow.agent.session.adapter.out.persistence.JdbcAgentTransactions;
import ai.slickflow.agent.session.application.SessionManagementService;
import ai.slickflow.agent.session.application.port.in.ManageSessions;
import ai.slickflow.agent.session.application.port.out.WorkspaceReadiness;
import java.time.Duration;
import java.util.Collection;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.codec.ServerCodecConfigurer;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.context.NoOpServerSecurityContextRepository;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatchers;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.reactive.config.WebFluxConfigurer;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.netty.http.client.HttpClient;

@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.REACTIVE)
@ConditionalOnProperty(prefix = "slickflow.agent.api", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(AgentApiSettings.class)
public class AgentApiConfiguration {
    @Bean
    ManageSessions manageSessions(AgentApiSettings settings, JdbcTemplate jdbc, PlatformTransactionManager transactions, Models models, WorkspaceReadiness workspaces) {
        return new SessionManagementService(new JdbcAgentStore(jdbc), new JdbcAgentTransactions(transactions),
                new ModelsModelPins(models), settings.policy(), UUID::randomUUID, new JdbcTurnStore(jdbc), workspaces);
    }
    @Bean ApiJson apiJson(AgentApiSettings settings) { return new ApiJson(settings.maxBodyBytes()); }
    @Bean WebFluxConfigurer agentApiCodecs(AgentApiSettings settings) {
        return new WebFluxConfigurer() {
            @Override public void configureHttpMessageCodecs(ServerCodecConfigurer configurer) {
                configurer.defaultCodecs().maxInMemorySize(settings.maxBodyBytes());
            }
        };
    }
    @Bean
    ReactiveJwtDecoder agentJwtDecoder(AgentApiSettings settings) {
        var client = WebClient.builder().clientConnector(new ReactorClientHttpConnector(HttpClient.create()
                .responseTimeout(Duration.ofSeconds(3))))
                .codecs(codecs -> codecs.defaultCodecs().maxInMemorySize(65536)).build();
        var decoder = NimbusReactiveJwtDecoder.withJwkSetUri(settings.jwkSetUri()).jwsAlgorithm(SignatureAlgorithm.RS256)
                .webClient(client).build();
        OAuth2TokenValidator<Jwt> claims = token -> {
            try {
                boolean valid = token.getExpiresAt() != null && token.getSubject() != null && !token.getSubject().isBlank()
                        && token.getSubject().length() <= 1024 && token.getSubject().chars().noneMatch(Character::isISOControl)
                        && token.getAudience().contains(settings.audience()) && validScopes(token);
                return valid ? OAuth2TokenValidatorResult.success() : invalidToken();
            } catch (RuntimeException invalid) { return invalidToken(); }
        };
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(new JwtTimestampValidator(Duration.ZERO),
                new JwtIssuerValidator(settings.issuer()), claims));
        return value -> decoder.decode(value).timeout(Duration.ofSeconds(5)).onErrorMap(failure ->
                failure instanceof JwtException ? failure : new BadJwtException("Token verification unavailable"));
    }
    @Bean
    @Order(0)
    SecurityWebFilterChain agentApiSecurity(ServerHttpSecurity http, ReactiveJwtDecoder decoder) {
        return http.securityMatcher(ServerWebExchangeMatchers.pathMatchers("/api/agent/v1", "/api/agent/v1/**"))
                .securityContextRepository(NoOpServerSecurityContextRepository.getInstance())
                .csrf(ServerHttpSecurity.CsrfSpec::disable).httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable).logout(ServerHttpSecurity.LogoutSpec::disable)
                .requestCache(ServerHttpSecurity.RequestCacheSpec::disable)
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((exchange, failure) -> ApiErrors.write(exchange, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED"))
                        .accessDeniedHandler((exchange, failure) -> ApiErrors.write(exchange, HttpStatus.FORBIDDEN, "FORBIDDEN")))
                .oauth2ResourceServer(oauth -> oauth.jwt(jwt -> jwt.jwtDecoder(decoder))
                        .authenticationEntryPoint((exchange, failure) -> ApiErrors.write(exchange, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED"))
                        .accessDeniedHandler((exchange, failure) -> ApiErrors.write(exchange, HttpStatus.FORBIDDEN, "FORBIDDEN")))
                .authorizeExchange(routes -> routes.anyExchange().authenticated()).build();
    }
    private static OAuth2TokenValidatorResult invalidToken() {
        return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
    }
    private static boolean validScopes(Jwt jwt) {
        Object scopes = jwt.getClaims().getOrDefault("scope", jwt.getClaims().get("scp"));
        if (scopes == null) return true;
        if (scopes instanceof String text) return text.length() <= 8192 && text.chars().noneMatch(Character::isISOControl)
                && (text.isBlank() || text.split(" ").length <= 128);
        if (scopes instanceof Collection<?> values) return values.size() <= 128 && values.stream().allMatch(value ->
                value instanceof String text && !text.isBlank() && text.length() <= 128
                        && text.chars().noneMatch(character -> Character.isISOControl(character) || Character.isWhitespace(character)));
        return false;
    }
}
