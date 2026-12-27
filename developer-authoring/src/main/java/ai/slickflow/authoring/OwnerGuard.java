package ai.slickflow.authoring;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.time.Instant;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import lombok.RequiredArgsConstructor;

/** Gate writes on server-side review and update restrictions, not an agent assertion. */
@RequiredArgsConstructor
public class OwnerGuard {
    private final JsonHttp http;
    private final PrivateFiles files;
    private final AuthoringProperties properties;

    public void verify(String token, String base) {
        if (!base.matches("main|epic/[0-9]+")) throw new IllegalArgumentException("Invalid PR base.");
        URI github = URI.create("https://api.github.com");
        String encoded = URLEncoder.encode(base, StandardCharsets.UTF_8);
        JsonNode rules = http.request(github, "GET", "/repos/skizzay/slickflow/rules/branches/" + encoded,
                token, null, 200);
        boolean reviews = false;
        boolean updates = false;
        for (JsonNode rule : rules) {
            if (rule.path("type").asText().equals("update")) {
                JsonNode set = http.request(github, "GET", "/repos/skizzay/slickflow/rulesets/"
                        + rule.path("ruleset_id").asInt(), token, null, 200);
                set = withOwnerEvidence(set);
                JsonNode bypass = set.path("bypass_actors");
                updates = set.path("enforcement").asText().equals("active") && bypass.size() == 1
                        && bypass.get(0).path("actor_type").asText().equals("RepositoryRole")
                        && bypass.get(0).path("actor_id").asInt() == 5
                        && bypass.get(0).path("bypass_mode").asText().equals("always");
            }
            if (rule.path("type").asText().equals("pull_request")) {
                JsonNode params = rule.path("parameters");
                JsonNode set = http.request(github, "GET", "/repos/skizzay/slickflow/rulesets/"
                        + rule.path("ruleset_id").asInt(), token, null, 200);
                set = withOwnerEvidence(set);
                reviews |= set.path("enforcement").asText().equals("active")
                        && set.has("bypass_actors") && set.path("bypass_actors").isEmpty()
                        && params.path("required_approving_review_count").asInt() >= 1
                        && params.path("require_code_owner_review").asBoolean()
                        && params.path("dismiss_stale_reviews_on_push").asBoolean()
                        && params.path("require_last_push_approval").asBoolean()
                        && params.path("required_review_thread_resolution").asBoolean();
            }
        }
        JsonNode owners = http.request(github, "GET", "/repos/skizzay/slickflow/contents/.github/CODEOWNERS?ref="
                + encoded, token, null, 200);
        String content = new String(Base64.getMimeDecoder().decode(owners.path("content").asText()),
                StandardCharsets.UTF_8).strip();
        if (!reviews || !updates || !content.equals("* @skizzay")) {
            throw new AuthoringFailure("Owner rules not ready: review=" + reviews + ", merge=" + updates
                    + ", owner declaration=" + content.equals("* @skizzay") + ". Authoring is gated.");
        }
    }
    private JsonNode withOwnerEvidence(JsonNode current) {
        if (current.has("bypass_actors")) return current;
        try {
            JsonNode snapshot = new ObjectMapper().readTree(files.read(
                    Path.of(properties.getBootstrapDirectory()).resolve("owner-rules.json")));
            if (!snapshot.path("repository").asText().equals("skizzay/slickflow")) throw new AuthoringFailure();
            JsonNode expected = snapshot.path("rulesets").path(current.path("id").asText());
            for (String key : new String[]{"id", "updated_at", "enforcement", "conditions", "rules", "source", "source_type"}) {
                boolean same = key.equals("updated_at")
                        ? Instant.parse(expected.path(key).asText()).equals(Instant.parse(current.path(key).asText()))
                        : expected.path(key).equals(current.path(key));
                if (!current.hasNonNull(key) || !same)
                    throw new AuthoringFailure("Owner ruleset readback differs on field: " + key);
            }
            if (!expected.has("bypass_actors")) throw new AuthoringFailure();
            return expected;
        } catch (AuthoringFailure error) {
            throw error;
        } catch (Exception error) {
            throw new AuthoringFailure("Owner ruleset snapshot is missing or differs from live revision; reverify using the owner identity.");
        }
    }

}
