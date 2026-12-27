package ai.slickflow.authoring;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.nio.file.Path;
import java.util.Map;
import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
public class OpenBaoCredentials {
    private final JsonHttp http;
    private final PrivateFiles files;
    private final AuthoringProperties properties;

    public JsonNode read() {
        URI origin = URI.create(properties.getOpenbaoOrigin());
        Path directory = Path.of(properties.getBootstrapDirectory());
        JsonNode auth = http.request(origin, "POST", "/v1/auth/approle/login", null, Map.of(
                "role_id", files.read(directory.resolve("role-id")),
                "secret_id", files.read(directory.resolve("secret-id"))), 200).path("auth");
        String token = auth.path("client_token").asText();
        if (token.isBlank()) throw new IllegalStateException("OpenBao login returned no session.");
        try {
            if (!auth.path("policies").toString().equals("[\"slickflow-developer-authoring\"]")
                    || auth.path("identity_policies").size() != 0
                    || !auth.path("token_policies").equals(auth.path("policies"))
                    || auth.path("lease_duration").asInt() < 1
                    || auth.path("lease_duration").asInt() > 60
                    || !auth.path("token_type").asText().equals("service")) {
                throw new IllegalStateException("OpenBao session scope or lifetime is not approved.");
            }
            JsonNode result = http.request(origin, "GET",
                    "/v1/secret/data/apps/slickflow/github-apps/developer", token, null, 200).path("data");
            if (result.path("metadata").path("destroyed").asBoolean()
                    || !result.path("metadata").path("deletion_time").asText().isEmpty()
                    || result.path("metadata").path("version").asInt() < 1) {
                throw new IllegalStateException("OpenBao credential version is unavailable.");
            }
            JsonNode data = result.path("data");
            for (String key : new String[]{"app_id", "client_id", "installation_id", "private_key_pem"}) {
                if (data.path(key).asText().isBlank()) throw new IllegalStateException("App record is incomplete.");
            }
            return data;
        } finally {
            http.request(origin, "POST", "/v1/auth/token/revoke-self", token, Map.of(), 204);
        }
    }
}
