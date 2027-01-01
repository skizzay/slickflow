package ai.slickflow.agent.session.domain;

/** Safe application failures; adapters choose transport status and never expose causes. */
public final class ApiFailure extends RuntimeException {
    public enum Code { INVALID_REQUEST, FORBIDDEN, NOT_FOUND, CONFLICT, MODEL_UNAVAILABLE, STORAGE_UNAVAILABLE, WORKSPACE_UNVERIFIED }
    private final Code code;
    public ApiFailure(Code code) {
        this(code, null);
    }
    public ApiFailure(Code code, Throwable cause) {
        super("Agent API operation failed: " + code.name(), cause);
        this.code = code;
    }
    public Code code() { return code; }
}
