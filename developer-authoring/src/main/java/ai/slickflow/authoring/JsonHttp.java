package ai.slickflow.authoring;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import lombok.RequiredArgsConstructor;

/** Blocking trusted CLI transport: verified HTTPS, bounded bodies, no redirects or raw diagnostics. */
@RequiredArgsConstructor
public class JsonHttp {
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient client;

    public JsonHttp() {
        this(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER).build());
    }

    public JsonNode request(URI origin, String method, String path, String token, Object body, int status) {
        int observedStatus = 0;
        try {
            if (!"https".equals(origin.getScheme()) || origin.getHost() == null
                    || origin.getUserInfo() != null || origin.getQuery() != null || origin.getFragment() != null
                    || !(origin.getPath().isEmpty() || origin.getPath().equals("/"))
                    || !path.startsWith("/") || path.startsWith("//")) {
                throw new IllegalArgumentException();
            }
            HttpRequest.Builder request = HttpRequest.newBuilder(origin.resolve(path))
                    .timeout(Duration.ofSeconds(20)).header("Accept", "application/json")
                    .header("User-Agent", "SlickFlow-Developer-Authoring");
            if (token != null) request.header("Authorization", "Bearer " + token);
            request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body)));
            if (body != null) request.header("Content-Type", "application/json");
            HttpResponse<InputStream> response = client.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
            observedStatus = response.statusCode();
            try (InputStream stream = response.body()) {
                if (status == 0 && method.equals("GET") && response.statusCode() == 404) return MissingNode.getInstance();
                if (response.statusCode() != (status == 0 ? 200 : status)) throw new AuthoringFailure();
                if (status == 204) return json.valueToTree(Map.of());
                byte[] bytes = stream.readNBytes(2_097_153);
                if (bytes.length > 2_097_152) throw new AuthoringFailure();
                JsonNode result = json.readTree(bytes);
                if (result == null) throw new AuthoringFailure();
                return result;
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new AuthoringFailure("Provider request interrupted.");
        } catch (Exception error) {
            throw new AuthoringFailure("Provider request failed (HTTP " + observedStatus + "); inspect access, TLS and provider state privately.");
        }
    }
}
