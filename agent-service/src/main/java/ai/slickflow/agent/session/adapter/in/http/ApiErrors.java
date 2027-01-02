package ai.slickflow.agent.session.adapter.in.http;

import ai.slickflow.agent.session.domain.ApiFailure;
import ai.slickflow.agent.session.domain.HistoryGap;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebExceptionHandler;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

/** Uniform bounded errors; transport and business exceptions never enter the public body. */
@Component
@Order(-2)
@ConditionalOnProperty(prefix = "slickflow.agent.api", name = "enabled", havingValue = "true")
public final class ApiErrors implements WebExceptionHandler {
    private static final JsonMapper JSON = new JsonMapper();
    public record Body(String code, UUID requestId) { }
    public record GapBody(String code, UUID requestId, long recoveryAfter) { }
    @Override public Mono<Void> handle(ServerWebExchange exchange, Throwable failure) {
        String path = exchange.getRequest().getPath().value();
        if (!(path.equals("/api/agent/v1") || path.startsWith("/api/agent/v1/")) || exchange.getResponse().isCommitted())
            return Mono.error(failure);
        int depth = 0;
        for (Throwable cause = failure; cause != null && depth++ < 16; cause = cause.getCause()) {
            if (cause instanceof DataBufferLimitException) return write(exchange, HttpStatus.PAYLOAD_TOO_LARGE, "PAYLOAD_TOO_LARGE");
            if (cause == cause.getCause()) break;
        }
        if (failure instanceof HistoryGap gap)
            return writeBody(exchange, HttpStatus.GONE, new GapBody("HISTORY_GAP", UUID.randomUUID(), gap.recoveryAfter()));
        if (failure instanceof ApiFailure api) {
            var status = switch (api.code()) {
                case INVALID_REQUEST -> HttpStatus.BAD_REQUEST;
                case FORBIDDEN -> HttpStatus.FORBIDDEN;
                case NOT_FOUND -> HttpStatus.NOT_FOUND;
                case CONFLICT, WORKSPACE_UNVERIFIED -> HttpStatus.CONFLICT;
                case MODEL_UNAVAILABLE, STORAGE_UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
            };
            return write(exchange, status, api.code().name());
        }
        if (failure instanceof IllegalArgumentException) return write(exchange, HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        if (failure instanceof ResponseStatusException status) {
            return switch (status.getStatusCode().value()) {
                case 401 -> write(exchange, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
                case 400 -> write(exchange, HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
                case 404 -> write(exchange, HttpStatus.NOT_FOUND, "NOT_FOUND");
                case 405 -> write(exchange, HttpStatus.METHOD_NOT_ALLOWED, "METHOD_NOT_ALLOWED");
                case 406 -> write(exchange, HttpStatus.NOT_ACCEPTABLE, "NOT_ACCEPTABLE");
                case 413 -> write(exchange, HttpStatus.PAYLOAD_TOO_LARGE, "PAYLOAD_TOO_LARGE");
                case 415 -> write(exchange, HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_MEDIA_TYPE");
                case 428 -> write(exchange, HttpStatus.PRECONDITION_REQUIRED, "PRECONDITION_REQUIRED");
                default -> write(exchange, HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR");
            };
        }
        return write(exchange, HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR");
    }
    public static Mono<Void> write(ServerWebExchange exchange, HttpStatus status, String code) {
        return writeBody(exchange, status, new Body(code, UUID.randomUUID()));
    }
    private static Mono<Void> writeBody(ServerWebExchange exchange, HttpStatus status, Object body) {
        var response = exchange.getResponse();
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        response.getHeaders().setCacheControl("no-store");
        if (status == HttpStatus.UNAUTHORIZED) response.getHeaders().set("WWW-Authenticate", "Bearer");
        byte[] bytes = JSON.writeValueAsBytes(body);
        return response.writeWith(Mono.just(response.bufferFactory().wrap(bytes)));
    }
}
