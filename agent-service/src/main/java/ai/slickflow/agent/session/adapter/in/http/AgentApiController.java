package ai.slickflow.agent.session.adapter.in.http;

import ai.slickflow.agent.session.application.port.in.ManageSessions;
import ai.slickflow.agent.session.domain.AgentState.Run;
import ai.slickflow.agent.session.domain.RunControl.Action;
import ai.slickflow.agent.session.domain.RunControl.Request;
import ai.slickflow.agent.session.domain.ApiFailure;
import ai.slickflow.agent.session.domain.ApiFailure.Code;
import ai.slickflow.agent.session.domain.ApiState.Caller;
import ai.slickflow.agent.session.domain.ApiState.PublicProfile;
import ai.slickflow.agent.session.domain.ApiState.Permission;
import ai.slickflow.agent.session.domain.ApiState.SessionView;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@RestController
@RequestMapping(path = "/api/agent/v1", produces = MediaType.APPLICATION_JSON_VALUE)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.REACTIVE)
@ConditionalOnProperty(prefix = "slickflow.agent.api", name = "enabled", havingValue = "true")
public final class AgentApiController {
    private final ManageSessions sessions;
    private final ApiJson json;
    public AgentApiController(ManageSessions sessions, ApiJson json) { this.sessions = sessions; this.json = json; }

    @PostMapping(path = "/sessions", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Mono<ResponseEntity<CreatedBody>> create(Authentication authentication, @RequestHeader HttpHeaders headers,
            @RequestBody Mono<byte[]> body) {
        return requiredBody(body).flatMap(bytes -> blocking(() -> {
            var request = json.create(bytes);
            var result = sessions.create(caller(authentication), request.projectId(), request.title(), key(headers));
            return ResponseEntity.created(URI.create("/api/agent/v1/sessions/" + result.id()))
                    .cacheControl(CacheControl.noStore()).eTag(Long.toString(result.version()))
                    .body(new CreatedBody(result.id(), result.version()));
        }));
    }

    @GetMapping("/sessions/{id}")
    public Mono<ResponseEntity<SessionBody>> session(Authentication authentication, @PathVariable String id) {
        return blocking(() -> {
            var view = sessions.session(caller(authentication), ApiJson.uuid(id));
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).eTag(Long.toString(view.session().version()))
                    .body(SessionBody.from(view));
        });
    }

    @PostMapping(path = "/sessions/{id}/runs", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Mono<ResponseEntity<SubmittedBody>> submit(Authentication authentication, @PathVariable String id,
            @RequestHeader HttpHeaders headers, @RequestBody Mono<byte[]> body) {
        return requiredBody(body).flatMap(bytes -> blocking(() -> {
            long version = expected(headers);
            var request = json.submit(bytes);
            var result = sessions.submit(caller(authentication), ApiJson.uuid(id), request.profileId(), request.input(), key(headers), version);
            return ResponseEntity.accepted().location(URI.create("/api/agent/v1/runs/" + result.runId()))
                    .cacheControl(CacheControl.noStore()).eTag(Long.toString(result.version()))
                    .body(new SubmittedBody(result.runId(), result.sessionId(), result.inputEventSequence(), result.version()));
        }));
    }

    @GetMapping("/runs/{id}")
    public Mono<ResponseEntity<RunBody>> run(Authentication authentication, @PathVariable String id) {
        return blocking(() -> {
            var run = sessions.run(caller(authentication), ApiJson.uuid(id));
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).eTag(Long.toString(run.version())).body(RunBody.from(run));
        });
    }

    @PostMapping(path = "/runs/{id}/{action:pause|resume|cancel}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Mono<ResponseEntity<ControlBody>> control(Authentication authentication, @PathVariable String id,
            @PathVariable String action, @RequestHeader HttpHeaders headers, @RequestBody Mono<byte[]> body) {
        return requiredBody(body).flatMap(bytes -> blocking(() -> {
            long version = expected(headers);
            var command = Action.valueOf(action.toUpperCase(Locale.ROOT));
            var profile = json.control(bytes);
            if (profile != null && command != Action.RESUME) throw new ApiFailure(Code.INVALID_REQUEST);
            var result = sessions.control(caller(authentication), new Request(ApiJson.uuid(id), command, profile, key(headers), version));
            return ResponseEntity.accepted().location(URI.create("/api/agent/v1/runs/" + result.runId()))
                    .cacheControl(CacheControl.noStore()).eTag(Long.toString(result.version()))
                    .body(new ControlBody(result.runId(), result.status().name(), result.version()));
        }));
    }

    @GetMapping("/model-profiles")
    public Mono<ResponseEntity<ProfilesBody>> profiles(Authentication authentication, @RequestParam String projectId) {
        return blocking(() -> ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new ProfilesBody(sessions.profiles(caller(authentication), ApiJson.uuid(projectId)))));
    }

    private static Caller caller(Authentication authentication) {
        if (!(authentication instanceof JwtAuthenticationToken token) || token.getToken().getIssuer() == null)
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        Set<String> scopes = token.getAuthorities().stream().map(authority -> authority.getAuthority())
                .filter(authority -> authority.startsWith("SCOPE_")).map(authority -> authority.substring(6))
                .filter(scope -> Arrays.stream(Permission.values()).anyMatch(permission -> permission.scope().equals(scope)))
                .collect(Collectors.toUnmodifiableSet());
        return new Caller(token.getToken().getIssuer().toString(), token.getToken().getSubject(), scopes);
    }
    private static UUID key(HttpHeaders headers) { return ApiJson.uuid(single(headers, "Idempotency-Key", false)); }
    private static long expected(HttpHeaders headers) {
        String value = single(headers, "If-Match", true).trim();
        if (!value.matches("\"(0|[1-9][0-9]{0,18})\"")) throw new ApiFailure(Code.INVALID_REQUEST);
        try { return Long.parseLong(value.substring(1, value.length() - 1)); }
        catch (NumberFormatException invalid) { throw new ApiFailure(Code.INVALID_REQUEST); }
    }
    private static String single(HttpHeaders headers, String name, boolean precondition) {
        var values = headers.get(name);
        if (values == null || values.isEmpty()) {
            if (precondition) throw new ResponseStatusException(HttpStatus.PRECONDITION_REQUIRED);
            throw new ApiFailure(Code.INVALID_REQUEST);
        }
        if (values.size() != 1) throw new ApiFailure(Code.INVALID_REQUEST);
        return values.getFirst();
    }
    private static Mono<byte[]> requiredBody(Mono<byte[]> body) {
        return body.switchIfEmpty(Mono.error(new ApiFailure(Code.INVALID_REQUEST)));
    }
    private static <T> Mono<T> blocking(Callable<T> operation) {
        return Mono.fromCallable(operation).subscribeOn(Schedulers.boundedElastic());
    }

    public record CreatedBody(UUID id, long version) { }
    public record SubmittedBody(UUID runId, UUID sessionId, long inputEventSequence, long version) { }
    public record ControlBody(UUID runId, String status, long version) { }
    public record ProfilesBody(List<PublicProfile> profiles) { }
    public record SessionBody(UUID id, UUID projectId, String title, String status, long version, long nextEventSequence, UUID currentRunId) {
        static SessionBody from(SessionView view) {
            var session = view.session();
            return new SessionBody(session.id(), session.projectId(), session.title(), session.status(), session.version(),
                    session.nextEventSequence(), view.currentRunId());
        }
    }
    public record RunBody(UUID id, UUID sessionId, UUID profileRevisionId, long inputEventSequence,
                          long checkpointSequence, String status, String nextAction, long version) {
        static RunBody from(Run run) {
            return new RunBody(run.id(), run.sessionId(), run.profileRevisionId(), run.inputEventSequence(), run.checkpointSequence(),
                    run.status().name(), run.nextAction(), run.version());
        }
    }
}
