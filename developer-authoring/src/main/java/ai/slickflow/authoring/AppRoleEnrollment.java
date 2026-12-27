package ai.slickflow.authoring;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;
import lombok.RequiredArgsConstructor;

/** One-time owner-local enrollment. Never reads or writes the GitHub app secret. */
@RequiredArgsConstructor
public class AppRoleEnrollment {
    private final JsonHttp http;
    private final PrivateFiles files;
    private final AuthoringProperties properties;

    public void enroll(String administratorToken) throws Exception {
        URI origin = URI.create(properties.getOpenbaoOrigin());
        JsonNode policies = http.request(origin, "GET", "/v1/auth/token/lookup-self", administratorToken, null, 200)
                .path("data").path("policies");
        for (JsonNode policy : policies) {
            if (policy.asText().equals("root")) throw new IllegalStateException("Use a short-lived non-root administrator session.");
        }
        Path directory = Path.of(properties.getBootstrapDirectory());
        if (!Files.exists(directory)) Files.createDirectory(directory,
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        files.verifyParent(directory);
        if (Files.exists(directory.resolve("role-id")) || Files.exists(directory.resolve("secret-id"))) {
            throw new IllegalStateException("Existing bootstrap must be reconciled, not overwritten.");
        }
        for (String path : new String[]{"/v1/sys/policies/acl/slickflow-developer-authoring",
                "/v1/auth/approle/role/slickflow-developer-authoring"}) {
            if (!http.request(origin, "GET", path, administratorToken, null, 0).isMissingNode()) {
                throw new IllegalStateException("Dedicated policy/role already exists; reconcile privately rather than overwrite.");
            }
        }
        // PUT creates only this dedicated policy/role. Existing infrastructure auth mounts are untouched.
        String policy = "path \"secret/data/apps/slickflow/github-apps/developer\" { capabilities = [\"read\"] }\n"
                + "path \"auth/token/revoke-self\" { capabilities = [\"update\"] }\n";
        http.request(origin, "PUT", "/v1/sys/policies/acl/slickflow-developer-authoring", administratorToken,
                Map.of("policy", policy), 204);
        http.request(origin, "POST", "/v1/auth/approle/role/slickflow-developer-authoring", administratorToken,
                Map.of("bind_secret_id", true, "secret_id_ttl", "0", "secret_id_num_uses", 0,
                        "token_ttl", "60s", "token_max_ttl", "60s", "token_no_default_policy", true,
                        "token_policies", new String[]{"slickflow-developer-authoring"}, "token_type", "service"), 204);
        String role = http.request(origin, "GET", "/v1/auth/approle/role/slickflow-developer-authoring/role-id",
                administratorToken, null, 200).path("data").path("role_id").asText();
        JsonNode secret = http.request(origin, "POST", "/v1/auth/approle/role/slickflow-developer-authoring/secret-id",
                administratorToken, Map.of(), 200).path("data");
        try {
            if (role.isBlank() || secret.path("secret_id").asText().isBlank()
                    || secret.path("secret_id_accessor").asText().isBlank()) {
                throw new IllegalStateException("AppRole response is incomplete; reconcile enrollment.");
            }
            files.write(directory.resolve("role-id"), role);
            files.write(directory.resolve("secret-id"), secret.path("secret_id").asText());
            files.write(directory.resolve("secret-id-accessor"), secret.path("secret_id_accessor").asText());
        } catch (Exception error) {
            http.request(origin, "POST", "/v1/auth/approle/role/slickflow-developer-authoring/secret-id-accessor/destroy",
                    administratorToken, Map.of("secret_id_accessor", secret.path("secret_id_accessor").asText()), 204);
            Files.deleteIfExists(directory.resolve("role-id"));
            throw error;
        }
    }
}
