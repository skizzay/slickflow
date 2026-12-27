package ai.slickflow.authoring;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Local connection metadata only. Secrets are never Spring properties. */
@Getter
@Setter
@ConfigurationProperties("slickflow.authoring")
public class AuthoringProperties {
    private String operation = "check";
    private String openbaoOrigin;
    private String bootstrapDirectory;
    private String requestFile;
}
