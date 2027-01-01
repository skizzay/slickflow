package ai.slickflow.agent.session.adapter.in.http;

import ai.slickflow.agent.session.application.port.in.ManageSessions;
import ai.slickflow.agent.session.domain.ApiFailure;
import ai.slickflow.agent.session.domain.ApiFailure.Code;
import ai.slickflow.agent.session.domain.ApiState.HistoryPage;
import ai.slickflow.agent.session.domain.HistoryGap;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.function.LongFunction;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import static ai.slickflow.agent.session.adapter.in.http.AgentApiController.blocking;
import static ai.slickflow.agent.session.adapter.in.http.AgentApiController.caller;

@RestController
@RequestMapping("/api/agent/v1/sessions/{id}/events")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.REACTIVE)
@ConditionalOnProperty(prefix = "slickflow.agent.api", name = "enabled", havingValue = "true")
@RequiredArgsConstructor
public final class AgentHistoryController {
    private final ManageSessions sessions;

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public Mono<ResponseEntity<HistoryPage>> history(Authentication authentication, @PathVariable String id,
            @RequestParam(defaultValue = "0") long after, @RequestParam(defaultValue = "50") int limit) {
        return blocking(() -> ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(sessions.history(caller(authentication), ApiJson.uuid(id), after, limit)));
    }

    @GetMapping(path = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Mono<ResponseEntity<Flux<ServerSentEvent<Object>>>> stream(Authentication authentication,
            @PathVariable String id, @RequestParam(required = false) Long after, @RequestHeader HttpHeaders headers) {
        return Mono.defer(() -> {
            var identity = caller(authentication);
            var expires = ((JwtAuthenticationToken) authentication).getToken().getExpiresAt();
            var sessionId = ApiJson.uuid(id);
            long start = cursor(after, headers);
            LongFunction<Mono<HistoryPage>> load = position -> blocking(() -> {
                if (!expires.isAfter(Instant.now())) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
                return sessions.history(identity, sessionId, position, 16);
            });
            return load.apply(start).map(first -> ResponseEntity.ok().contentType(MediaType.TEXT_EVENT_STREAM)
                    .cacheControl(CacheControl.noStore())
                    .body(events(first, load).takeUntilOther(Mono.delay(remaining(expires)))));
        });
    }

    private static Duration remaining(Instant expiry) {
        var duration = Duration.between(Instant.now(), expiry);
        return duration.isNegative() ? Duration.ZERO : duration;
    }

    private static long cursor(Long after, HttpHeaders headers) {
        var ids = headers.get("Last-Event-ID");
        if (ids == null) return after == null ? 0 : after;
        if (after != null || ids.size() != 1 || !ids.getFirst().matches("[0-9]{1,19}"))
            throw new ApiFailure(Code.INVALID_REQUEST);
        return Long.parseLong(ids.getFirst());
    }

    static Flux<ServerSentEvent<Object>> events(HistoryPage first, LongFunction<Mono<HistoryPage>> load) {
        return Flux.defer(() -> {
            var cursor = new long[]{first.nextAfter()};
            var pause = new boolean[]{!first.hasMore()};
            return emit(first).concatWith(Flux.defer(() -> {
                var wait = pause[0] ? Mono.delay(Duration.ofSeconds(1)).then() : Mono.<Void>empty();
                return wait.then(Mono.defer(() -> load.apply(cursor[0]))).flatMapMany(page -> {
                    cursor[0] = page.nextAfter();
                    pause[0] = !page.hasMore();
                    return emit(page);
                });
            }).repeat()).onErrorResume(HistoryGap.class, gap -> Flux.just(ServerSentEvent.<Object>builder()
                    .event("history-gap").data(Map.of("code", "HISTORY_GAP", "recoveryAfter", gap.recoveryAfter())).build()))
                    .onErrorResume(ApiFailure.class, failure -> Flux.empty())
                    .onErrorResume(ResponseStatusException.class, failure -> Flux.empty());
        });
    }

    private static Flux<ServerSentEvent<Object>> emit(HistoryPage page) {
        if (page.events().isEmpty()) return Flux.just(ServerSentEvent.<Object>builder().comment("keepalive").build());
        return Flux.fromIterable(page.events()).map(event -> ServerSentEvent.<Object>builder(event)
                .id(Long.toString(event.sequence())).event(event.type()).build());
    }
}
