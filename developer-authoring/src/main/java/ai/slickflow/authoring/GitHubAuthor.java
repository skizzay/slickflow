package ai.slickflow.authoring;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.util.Map;
import lombok.RequiredArgsConstructor;

/** A deliberately closed authoring interface. No arbitrary HTTP or merge operation. */
@RequiredArgsConstructor
public class GitHubAuthor {
    private final JsonHttp http;
    private final OwnerGuard guard;

    public JsonNode execute(String operation, JsonNode request, String token) {
        URI github = URI.create("https://api.github.com");
        if (operation.equals("check")) {
            return http.request(github, "GET", "/repos/skizzay/slickflow", token, null, 200);
        }
        String base = request.path("base").asText();
        guard.verify(token, base);
        String branch = request.path("branch").asText();
        if (!branch.matches("feature/[0-9]+-[0-9]+-[a-z0-9-]+")) {
            throw new IllegalArgumentException("Use an issue-linked feature/Epic story branch.");
        }
        if (operation.equals("commit")) {
            String expected = request.path("expectedHeadOid").asText();
            if (!expected.matches("[0-9a-f]{40}")) throw new IllegalArgumentException("Exact head required.");
            JsonNode changes = request.path("fileChanges");
            if (!changes.isObject() || changes.isEmpty()) throw new IllegalArgumentException("File changes required.");
            return graphql(token, "mutation($input:CreateCommitOnBranchInput!){createCommitOnBranch(input:$input){commit{oid}}}",
                    Map.of("input", Map.of("branch", Map.of("repositoryNameWithOwner", "skizzay/slickflow",
                            "branchName", branch), "expectedHeadOid", expected,
                            "message", Map.of("headline", request.path("message").asText()), "fileChanges", changes)));
        }
        if (operation.equals("pr")) {
            // PR creation is draft-only. Human review remains required after ready-for-review.
            return http.request(github, "POST", "/repos/skizzay/slickflow/pulls", token, Map.of(
                    "head", branch, "base", base, "title", request.path("title").asText(),
                    "body", request.path("body").asText(), "draft", true), 201);
        }
        if (operation.equals("update-pr") || operation.equals("ready")) {
            int number = request.path("number").asInt();
            if (number < 1) throw new IllegalArgumentException("PR number required.");
            JsonNode pr = http.request(github, "GET", "/repos/skizzay/slickflow/pulls/" + number, token, null, 200);
            if (!pr.path("head").path("ref").asText().equals(branch)
                    || !pr.path("base").path("ref").asText().equals(base)
                    || !pr.path("state").asText().equals("open")
                    || !pr.path("user").path("type").asText().equals("Bot")) {
                throw new AuthoringFailure("PR is not an open app-authored PR on the requested branch/base.");
            }
            if (operation.equals("ready")) {
                if (pr.path("draft").asBoolean()) {
                    graphql(token, "mutation($input:MarkPullRequestReadyForReviewInput!){markPullRequestReadyForReview(input:$input){pullRequest{number}}}",
                            Map.of("input", Map.of("pullRequestId", pr.path("node_id").asText())));
                }
                http.request(github, "POST", "/repos/skizzay/slickflow/pulls/" + number + "/requested_reviewers", token,
                        Map.of("reviewers", new String[]{"copilot-pull-request-reviewer[bot]"}), 201);
                JsonNode reviewers = graphql(token,
                        "query($number:Int!){repository(owner:\"skizzay\",name:\"slickflow\"){pullRequest(number:$number){reviewRequests(first:100){nodes{requestedReviewer{... on Bot{login} ... on User{login}}}}}}}",
                        Map.of("number", number));
                boolean accepted = false;
                for (JsonNode user : reviewers.path("repository").path("pullRequest").path("reviewRequests").path("nodes")) {
                    if (user.path("requestedReviewer").path("login").asText().equals("copilot-pull-request-reviewer")) accepted = true;
                }
                if (!accepted) throw new AuthoringFailure("PR is ready, but Copilot request was not confirmed; report and reconcile.");
                return pr;
            }
            return http.request(github, "PATCH", "/repos/skizzay/slickflow/pulls/" + number, token,
                    Map.of("title", request.path("title").asText(), "body", request.path("body").asText()), 200);
        }
        throw new IllegalArgumentException("Supported operations: check, commit, pr, update-pr, ready. No merge operation.");
    }

    private JsonNode graphql(String token, String query, Object variables) {
        JsonNode result = http.request(URI.create("https://api.github.com"), "POST", "/graphql", token,
                Map.of("query", query, "variables", variables), 200);
        if (result.has("errors")) throw new AuthoringFailure("GitHub mutation rejected; reconcile branch state before retry.");
        return result.path("data");
    }
}
