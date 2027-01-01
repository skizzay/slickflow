package ai.slickflow.agent.session.adapter.in.http;

import ai.slickflow.agent.session.domain.ApiState.Caller;
import ai.slickflow.agent.session.domain.ApiState.Permission;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

final class AgentHttpRequests {
    private AgentHttpRequests() {}

    static JwtAuthenticationToken jwt(Authentication authentication) {
        if (!(authentication instanceof JwtAuthenticationToken token) || token.getToken().getIssuer() == null)
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        return token;
    }

    static Caller caller(Authentication authentication) {
        var token = jwt(authentication);
        Set<String> scopes = token.getAuthorities().stream().map(authority -> authority.getAuthority())
                .filter(authority -> authority.startsWith("SCOPE_")).map(authority -> authority.substring(6))
                .filter(scope -> Arrays.stream(Permission.values()).anyMatch(permission -> permission.scope().equals(scope)))
                .collect(Collectors.toUnmodifiableSet());
        return new Caller(token.getToken().getIssuer().toString(), token.getToken().getSubject(), scopes);
    }

    static <T> Mono<T> blocking(Callable<T> operation) {
        return Mono.fromCallable(operation).subscribeOn(Schedulers.boundedElastic());
    }
}
