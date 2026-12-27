package ai.slickflow.authoring;

import lombok.NoArgsConstructor;

/** Only deliberately sanitized, application-authored messages may reach the terminal. */
@NoArgsConstructor
public class AuthoringFailure extends IllegalStateException {
    public AuthoringFailure(String message) {
        super(message);
    }
}
