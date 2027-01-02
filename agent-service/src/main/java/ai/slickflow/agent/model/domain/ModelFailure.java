package ai.slickflow.agent.model.domain;

public final class ModelFailure extends RuntimeException {
    public enum Code {
        DISABLED, NOT_FOUND, UNQUALIFIED, INCOMPATIBLE, UNAVAILABLE, PREFLIGHT_UNAVAILABLE, TIMEOUT,
        OVERLOADED, DEADLINE, TOKEN_LIMIT, RESPONSE_LIMIT, MALFORMED_OUTPUT, INVALID_REQUEST, CONFLICT
    }
    private final Code code;
    public ModelFailure(Code code) {
        super("Model operation failed: " + code.name());
        this.code = code;
    }
    public Code code() { return code; }
}
