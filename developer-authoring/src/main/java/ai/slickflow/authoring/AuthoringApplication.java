package ai.slickflow.authoring;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
@EnableConfigurationProperties(AuthoringProperties.class)
public class AuthoringApplication {
    public static void main(String[] args) {
        try (var context = SpringApplication.run(AuthoringApplication.class, args)) {
            // A single command, no resident HTTP server or credential-bearing subprocess.
        } catch (Exception error) {
            Throwable cause = error;
            while (cause != null && !(cause instanceof AuthoringFailure)) cause = cause.getCause();
            System.err.println(cause == null ? "Authoring failed. Inspect setup and reconcile provider state before retrying."
                    : cause.getMessage());
            System.exit(1);
        }
    }

    @Bean
    ApplicationRunner authoring(AuthoringProperties properties) {
        return arguments -> {
            if (!Set.of("enroll", "check", "commit", "pr", "update-pr", "ready")
                    .contains(properties.getOperation())) throw new IllegalArgumentException("Unsupported authoring operation.");
            JsonHttp http = new JsonHttp();
            PrivateFiles files = new PrivateFiles();
            if (properties.getOperation().equals("enroll")) {
                if (System.console() == null) throw new IllegalStateException("Enrollment requires the owner's interactive terminal.");
                char[] token = System.console().readPassword("Short-lived NON-ROOT OpenBao administrator session (hidden): ");
                try {
                    new AppRoleEnrollment(http, files, properties).enroll(new String(token));
                } finally {
                    Arrays.fill(token, '\0');
                }
                System.out.println("AppRole enrolled and protected bootstrap files saved. Owner session was not retained.");
                return;
            }
            JsonNode credentials = new OpenBaoCredentials(http, files, properties).read();
            ObjectMapper json = new ObjectMapper();
            if (!properties.getOperation().equals("check") && Files.size(Path.of(properties.getRequestFile())) > 1_048_576)
                throw new AuthoringFailure("Authoring request exceeds 1 MiB.");
            JsonNode request = properties.getOperation().equals("check") ? json.valueToTree(Map.of())
                    : json.readTree(Files.readString(Path.of(properties.getRequestFile())));
            JsonNode result = new AppSession(http, Clock.systemUTC()).use(credentials, token ->
                    new GitHubAuthor(http, new OwnerGuard(http, files, properties)).execute(properties.getOperation(), request, token));
            // Do not print arbitrary provider bodies or credentials, including on failure.
            if (properties.getOperation().equals("check")) {
                System.out.println("SlickFlow Developer authentication and single-repository token scope verified; token revocation confirmed. No writes performed.");
            } else {
                String oid = result.path("createCommitOnBranch").path("commit").path("oid").asText();
                if (oid.matches("[0-9a-f]{40}")) System.out.println("Commit: " + oid);
                int number = result.path("number").asInt();
                if (number > 0) System.out.println("PR: https://github.com/skizzay/slickflow/pull/" + number);
                System.out.println("Authoring operation completed and token revocation confirmed.");
            }
        };
    }
}
