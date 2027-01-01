package ai.slickflow.agent.session.adapter.in.http;

import ai.slickflow.agent.session.application.port.in.ManageSessions;
import ai.slickflow.agent.session.domain.ApiFailure;
import ai.slickflow.agent.session.domain.ApiFailure.Code;
import ai.slickflow.agent.session.domain.ApiState.HistoryPage;
import ai.slickflow.agent.session.domain.HistoryGap;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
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
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import static ai.slickflow.agent.session.adapter.in.http.AgentHttpRequests.blocking;
import static ai.slickflow.agent.session.adapter.in.http.AgentHttpRequests.caller;
import static ai.slickflow.agent.session.adapter.in.http.AgentHttpRequests.jwt;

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
            var expires = jwt(authentication).getToken().getExpiresAt();
            var clock = Clock.systemUTC();
            var sessionId = ApiJson.uuid(id);
            long start = cursor(after, headers);
            LongFunction<Mono<HistoryPage>> load = position -> blocking(() -> {
                requireLive(expires, clock);
                return sessions.history(identity, sessionId, position, 16);
            });
            return load.apply(start).map(first -> {
                requireLive(expires, clock);
                return ResponseEntity.ok().contentType(MediaType.TEXT_EVENT_STREAM).cacheControl(CacheControl.noStore())
                        .body(withinTokenLifetime(events(first, load), expires, clock));
            });
        });
    }

    private static void requireLive(Instant expiry, Clock clock) {
        if (!expiry.isAfter(clock.instant())) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
    }

    static <T> Flux<T> withinTokenLifetime(Flux<T> frames, Instant expiry, Clock clock) {
        return Flux.defer(() -> {
            var remaining = Duration.between(clock.instant(), expiry);
            if (remaining.isZero() || remaining.isNegative()) return Flux.empty();
            return frames.takeWhile(frame -> expiry.isAfter(clock.instant()))
                    .takeUntilOther(Mono.delay(remaining));
        });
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
            var position = new AtomicReference<>(Position.after(first));
            return emit(first).concatWith(Flux.defer(() -> {
                var next = position.get();
                var wait = next.caughtUp() ? Mono.delay(Duration.ofSeconds(1)).then() : Mono.<Void>empty();
                return wait.then(Mono.defer(() -> load.apply(next.sequence()))).flatMapMany(page -> {
                    position.set(Position.after(page));
                    return emit(page);
                });
            }).repeat()).onErrorResume(HistoryGap.class, gap -> Flux.just(ServerSentEvent.<Object>builder()
                    .event("history-gap").data(Map.of("code", "HISTORY_GAP", "recoveryAfter", gap.recoveryAfter())).build()))
                    .onErrorResume(ApiFailure.class, failure -> Flux.empty())
                    .onErrorResume(ResponseStatusException.class, failure -> Flux.empty());
        });
    }

    private record Position(long sequence, boolean caughtUp) {
        static Position after(HistoryPage page) { return new Position(page.nextAfter(), !page.hasMore()); }
    }

    private static Flux<ServerSentEvent<Object>> emit(HistoryPage page) {
        if (page.events().isEmpty()) return Flux.just(ServerSentEvent.<Object>builder().comment("keepalive").build());
        return Flux.fromIterable(page.events()).map(event -> ServerSentEvent.<Object>builder(event)
                .id(Long.toString(event.sequence())).event(event.type()).build());
    }
}
