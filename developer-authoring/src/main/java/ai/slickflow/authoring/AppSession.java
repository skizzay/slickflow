package ai.slickflow.authoring;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.StringReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.RSAPrivateKey;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo;
import org.bouncycastle.openssl.PEMKeyPair;
import org.bouncycastle.openssl.PEMParser;
import org.bouncycastle.openssl.jcajce.JcaPEMKeyConverter;

@RequiredArgsConstructor
public class AppSession {
    private final JsonHttp http;
    private final Clock clock;

    public <T> T use(JsonNode credentials, SessionWork<T> work) {
        URI github = URI.create("https://api.github.com");
        String jwt = jwt(credentials);
        JsonNode app = http.request(github, "GET", "/app", jwt, null, 200);
        if (!app.path("id").asText().equals(credentials.path("app_id").asText())
                || !app.path("client_id").asText().equals(credentials.path("client_id").asText())) {
            throw new IllegalStateException("App identity does not match the enrolled record.");
        }
        String installation = credentials.path("installation_id").asText();
        if (!installation.matches("[1-9][0-9]*")) throw new IllegalStateException("Invalid installation identity.");
        JsonNode installed = http.request(github, "GET", "/app/installations/" + installation, jwt, null, 200);
        if (!installed.path("account").path("login").asText().equals("skizzay")
                || !installed.path("app_id").asText().equals(credentials.path("app_id").asText())
                || !installed.path("repository_selection").asText().equals("selected")
                || !installed.path("suspended_at").isNull()) {
            throw new IllegalStateException("Installation owner, selection or status differs from approval.");
        }
        JsonNode issued = http.request(github, "POST", "/app/installations/" + installation + "/access_tokens",
                jwt, Map.of("repositories", List.of("slickflow"), "permissions",
                        Map.of("contents", "write", "pull_requests", "write")), 201);
        String token = issued.path("token").asText();
        if (token.isBlank()) throw new IllegalStateException("GitHub returned no token.");
        try {
            Instant expires = Instant.parse(issued.path("expires_at").asText());
            if (!expires.isAfter(clock.instant().plusSeconds(60))
                    || expires.isAfter(clock.instant().plusSeconds(3660))) {
                throw new IllegalStateException("Unexpected installation token lifetime.");
            }
            JsonNode permissions = issued.path("permissions");
            if (!permissions.path("contents").asText().equals("write")
                    || !permissions.path("pull_requests").asText().equals("write")) {
                throw new IllegalStateException("Unexpected installation token permissions.");
            }
            permissions.fields().forEachRemaining(entry -> {
                if (!List.of("contents", "pull_requests", "metadata").contains(entry.getKey())) {
                    throw new IllegalStateException("Installation token has excess permissions.");
                }
            });
            JsonNode repositories = http.request(github, "GET", "/installation/repositories", token, null, 200);
            if (repositories.path("total_count").asInt() != 1
                    || repositories.path("repositories").size() != 1
                    || !repositories.path("repositories").get(0).path("full_name").asText().equals("skizzay/slickflow")) {
                throw new IllegalStateException("Token is not scoped to the approved repository.");
            }
            return work.run(token);
        } finally {
            http.request(github, "DELETE", "/installation/token", token, null, 204);
        }
    }

    String jwt(JsonNode credentials) {
        try (PEMParser parser = new PEMParser(new StringReader(credentials.path("private_key_pem").asText()))) {
            Object parsed = parser.readObject();
            JcaPEMKeyConverter converter = new JcaPEMKeyConverter();
            PrivateKey key = parsed instanceof PEMKeyPair pair ? converter.getKeyPair(pair).getPrivate()
                    : converter.getPrivateKey((PrivateKeyInfo) parsed);
            if (!(key instanceof RSAPrivateKey)) throw new IllegalStateException();
            ObjectMapper json = new ObjectMapper();
            Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
            String header = encoder.encodeToString(json.writeValueAsBytes(Map.of("alg", "RS256", "typ", "JWT")));
            Map<String, Object> claims = new LinkedHashMap<>();
            claims.put("iss", credentials.path("client_id").asText());
            claims.put("iat", clock.instant().minusSeconds(60).getEpochSecond());
            claims.put("exp", clock.instant().plusSeconds(300).getEpochSecond());
            String message = header + "." + encoder.encodeToString(json.writeValueAsBytes(claims));
            Signature signer = Signature.getInstance("SHA256withRSA");
            signer.initSign(key);
            signer.update(message.getBytes(StandardCharsets.US_ASCII));
            return message + "." + encoder.encodeToString(signer.sign());
        } catch (Exception error) {
            throw new IllegalStateException("App signing failed; verify the enrolled PEM privately.");
        }
    }

    @FunctionalInterface
    public interface SessionWork<T> {
        T run(String token);
    }
}
