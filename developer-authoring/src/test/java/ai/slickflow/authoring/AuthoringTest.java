package ai.slickflow.authoring;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import java.io.StringWriter;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Map;
import org.bouncycastle.openssl.jcajce.JcaPEMWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySourcesPropertyResolver;
import org.springframework.core.io.ClassPathResource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AuthoringTest {
    private final ObjectMapper json = new ObjectMapper();
    private final URI bao = URI.create("https://bao.example.invalid");
    private final URI github = URI.create("https://api.github.com");
    private final JsonHttp http = mock(JsonHttp.class);
    @TempDir Path directory;

    @Test
    void packagedYamlBindsSafeNonWebDefaults() throws Exception {
        var sources = new MutablePropertySources();
        new YamlPropertySourceLoader().load("packaged", new ClassPathResource("application.yaml"))
                .forEach(sources::addLast);
        var resolver = new PropertySourcesPropertyResolver(sources);
        assertEquals("none", resolver.getProperty("spring.main.web-application-type"));
        assertEquals("OFF", resolver.getProperty("logging.level.root"));
        var properties = new Binder(ConfigurationPropertySources.from(sources))
                .bind("slickflow.authoring", Bindable.of(AuthoringProperties.class)).get();
        assertEquals("check", properties.getOperation());
        assertEquals("", properties.getOpenbaoOrigin());
    }

    @Test
    void privateBootstrapRejectsBroadPermissionsAndSymlinks() throws Exception {
        Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
        var files = new PrivateFiles();
        Path key = directory.resolve("key");
        files.write(key, "synthetic");
        assertEquals("synthetic", files.read(key));
        Files.setPosixFilePermissions(key, PosixFilePermissions.fromString("rw-r--r--"));
        assertThrows(IllegalStateException.class, () -> files.read(key));
        Path link = directory.resolve("link");
        Files.createSymbolicLink(link, key);
        assertThrows(IllegalStateException.class, () -> files.read(link));
        assertThrows(Exception.class, () -> files.write(key, "replacement"));
    }

    @Test
    void baoRevokesSessionEvenWhenScopeIsTooBroad() throws Exception {
        var properties = bootstrap();
        when(http.request(eq(bao), eq("POST"), eq("/v1/auth/approle/login"), isNull(), any(), eq(200)))
                .thenReturn(json.readTree("{\"auth\":{\"client_token\":\"synthetic-bao\",\"policies\":[\"default\"]}}"));
        assertThrows(IllegalStateException.class, () -> new OpenBaoCredentials(http, new PrivateFiles(), properties).read());
        verify(http).request(bao, "POST", "/v1/auth/token/revoke-self", "synthetic-bao", Map.of(), 204);
        verify(http, never()).request(eq(bao), eq("GET"), anyString(), anyString(), any(), anyInt());
    }

    @Test
    void baoReadsOnlyAppRecordAndRevokesBeforeReturning() throws Exception {
        var properties = bootstrap();
        when(http.request(eq(bao), eq("POST"), eq("/v1/auth/approle/login"), isNull(), any(), eq(200)))
                .thenReturn(json.readTree("""
                {"auth":{"client_token":"synthetic-bao","policies":["slickflow-developer-authoring"],
                "token_policies":["slickflow-developer-authoring"],"identity_policies":[],
                "lease_duration":60,"token_type":"service"}}
                """));
        when(http.request(bao, "GET", "/v1/secret/data/apps/slickflow/github-apps/developer", "synthetic-bao", null, 200))
                .thenReturn(json.readTree("""
                {"data":{"metadata":{"version":1,"destroyed":false,"deletion_time":""},
                "data":{"app_id":"123","client_id":"Iv1.synthetic","installation_id":"456","private_key_pem":"synthetic"}}}
                """));
        assertEquals("123", new OpenBaoCredentials(http, new PrivateFiles(), properties).read().path("app_id").asText());
        verify(http).request(bao, "POST", "/v1/auth/token/revoke-self", "synthetic-bao", Map.of(), 204);
    }

    @Test
    void rootEnrollmentIsRefused() throws Exception {
        var properties = bootstrap();
        when(http.request(bao, "GET", "/v1/auth/token/lookup-self", "owner-session", null, 200))
                .thenReturn(json.readTree("{\"data\":{\"policies\":[\"root\"]}}"));
        assertThrows(IllegalStateException.class, () -> new AppRoleEnrollment(http, new PrivateFiles(), properties).enroll("owner-session"));
        verify(http, never()).request(eq(bao), eq("PUT"), anyString(), anyString(), any(), anyInt());
    }

    @Test
    void disposableRsaKeyProducesVerifiableShortLivedAppJwt() throws Exception {
        KeyPair pair = KeyPairGenerator.getInstance("RSA").generateKeyPair();
        StringWriter pem = new StringWriter();
        try (var writer = new JcaPEMWriter(pem)) { writer.writeObject(pair.getPrivate()); }
        Instant now = Instant.parse("2026-12-27T12:00:00Z");
        var session = new AppSession(http, Clock.fixed(now, ZoneOffset.UTC));
        JsonNode credentials = json.valueToTree(Map.of("client_id", "Iv1.synthetic", "private_key_pem", pem.toString()));
        String[] jwt = session.jwt(credentials).split("\\.");
        JsonNode claims = json.readTree(Base64.getUrlDecoder().decode(jwt[1]));
        assertEquals("Iv1.synthetic", claims.path("iss").asText());
        assertEquals(now.plusSeconds(300).getEpochSecond(), claims.path("exp").asLong());
        Signature verifier = Signature.getInstance("SHA256withRSA");
        verifier.initVerify(pair.getPublic());
        verifier.update((jwt[0] + "." + jwt[1]).getBytes(StandardCharsets.US_ASCII));
        assertTrue(verifier.verify(Base64.getUrlDecoder().decode(jwt[2])));
    }

    @Test
    void guardRejectsZeroApprovalOrAbsentMergeRestriction() throws Exception {
        when(http.request(eq(github), eq("GET"), eq("/repos/skizzay/slickflow/rules/branches/epic%2F129"), eq("token"), isNull(), eq(200)))
                .thenReturn(json.readTree("[]"));
        when(http.request(eq(github), eq("GET"), eq("/repos/skizzay/slickflow/contents/.github/CODEOWNERS?ref=epic%2F129"), eq("token"), isNull(), eq(200)))
                .thenReturn(json.valueToTree(Map.of("content", Base64.getEncoder().encodeToString("* @skizzay\n".getBytes()))));
        assertThrows(IllegalStateException.class, () -> new OwnerGuard(http, new PrivateFiles(), new AuthoringProperties()).verify("token", "epic/129"));
    }

    @Test
    void authorHasNoMergeOperationAndDoesNotWriteOnGuardFailure() throws Exception {
        var guard = mock(OwnerGuard.class);
        var author = new GitHubAuthor(http, guard);
        var request = json.valueToTree(Map.of("base", "epic/129", "branch", "feature/129-175-authoring"));
        assertThrows(IllegalArgumentException.class, () -> author.execute("merge", request, "token"));
        verify(http, never()).request(any(), anyString(), anyString(), anyString(), any(), anyInt());
    }

    @Test
    void installationTokensAreRevokedOnSuccessAndWrongRepository() throws Exception {
        var pair = KeyPairGenerator.getInstance("RSA").generateKeyPair();
        var pem = new StringWriter();
        try (var writer = new JcaPEMWriter(pem)) { writer.writeObject(pair.getPrivate()); }
        var credentials = json.valueToTree(Map.of("app_id", "123", "client_id", "Iv1.synthetic",
                "installation_id", "456", "private_key_pem", pem.toString()));
        when(http.request(eq(github), eq("GET"), eq("/app"), anyString(), isNull(), eq(200)))
                .thenReturn(json.readTree("{\"id\":123,\"client_id\":\"Iv1.synthetic\"}"));
        when(http.request(eq(github), eq("GET"), eq("/app/installations/456"), anyString(), isNull(), eq(200)))
                .thenReturn(json.readTree("""
                {"app_id":123,"account":{"login":"skizzay"},"repository_selection":"selected","suspended_at":null}
                """));
        when(http.request(eq(github), eq("POST"), eq("/app/installations/456/access_tokens"), anyString(), any(), eq(201)))
                .thenReturn(json.readTree("""
                {"token":"synthetic-github","expires_at":"2026-12-27T13:00:00Z",
                "permissions":{"contents":"write","pull_requests":"write","metadata":"read"}}
                """));
        when(http.request(github, "GET", "/installation/repositories", "synthetic-github", null, 200))
                .thenReturn(json.readTree("{\"total_count\":1,\"repositories\":[{\"full_name\":\"skizzay/slickflow\"}]}"));
        var session = new AppSession(http, Clock.fixed(Instant.parse("2026-12-27T12:01:00Z"), ZoneOffset.UTC));
        assertEquals("ok", session.use(credentials, token -> "ok"));
        verify(http).request(github, "DELETE", "/installation/token", "synthetic-github", null, 204);
        when(http.request(github, "GET", "/installation/repositories", "synthetic-github", null, 200))
                .thenReturn(json.readTree("{\"total_count\":2,\"repositories\":[]}"));
        assertThrows(IllegalStateException.class, () -> session.use(credentials, token -> "not reached"));
        verify(http, times(2)).request(github, "DELETE", "/installation/token", "synthetic-github", null, 204);
    }

    @Test
    void successfulOwnerGuardPermitsOnlyDraftPrCreation() throws Exception {
        var guard = mock(OwnerGuard.class);
        JsonNode request = json.valueToTree(Map.of("base", "epic/129", "branch", "feature/129-175-authoring",
                "title", "Synthetic change", "body", "Synthetic review context"));
        new GitHubAuthor(http, guard).execute("pr", request, "token");
        verify(guard).verify("token", "epic/129");
        verify(http).request(github, "POST", "/repos/skizzay/slickflow/pulls", "token", Map.of(
                "head", "feature/129-175-authoring", "base", "epic/129", "title", "Synthetic change",
                "body", "Synthetic review context", "draft", true), 201);
    }

    @Test
    void guardFailureStopsMutationBeforeProviderCall() throws Exception {
        var guard = mock(OwnerGuard.class);
        doThrow(new IllegalStateException("gated")).when(guard).verify("token", "epic/129");
        JsonNode request = json.valueToTree(Map.of("base", "epic/129", "branch", "feature/129-175-authoring"));
        assertThrows(IllegalStateException.class, () -> new GitHubAuthor(http, guard).execute("pr", request, "token"));
        verify(http, never()).request(any(), anyString(), anyString(), anyString(), any(), anyInt());
    }

    @Test
    @SuppressWarnings("unchecked")
    void transportRejectsHttpAndRedactsRedirectErrorBody() throws Exception {
        HttpClient client = mock(HttpClient.class);
        JsonHttp transport = new JsonHttp(client);
        assertThrows(IllegalStateException.class, () -> transport.request(URI.create("http://untrusted.invalid"),
                "GET", "/credential", "synthetic-secret", null, 200));
        HttpResponse<InputStream> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(302);
        when(response.body()).thenReturn(new ByteArrayInputStream("upstream secret diagnostic".getBytes()));
        when(client.send(any(), any(HttpResponse.BodyHandler.class))).thenReturn(response);
        Exception error = assertThrows(IllegalStateException.class,
                () -> transport.request(bao, "GET", "/v1/test", "synthetic-secret", null, 200));
        assertFalse(error.toString().contains("synthetic-secret"));
        assertFalse(error.toString().contains("upstream secret diagnostic"));
    }

    @Test
    void exactCheckedInOwnerPoliciesPermitGuardAndAppBypassIsRejected() throws Exception {
        Path root = Path.of("").toAbsolutePath();
        while (!Files.exists(root.resolve(".github/developer-owner-review-ruleset.json"))) root = root.getParent();
        JsonNode review = json.readTree(Files.readString(root.resolve(".github/developer-owner-review-ruleset.json")));
        JsonNode merge = json.readTree(Files.readString(root.resolve(".github/developer-owner-merge-ruleset.json")));
        var rules = json.createArrayNode();
        var prRule = review.path("rules").get(0).deepCopy();
        ((ObjectNode) prRule).put("ruleset_id", 1);
        rules.add(prRule);
        rules.add(json.valueToTree(Map.of("type", "update", "ruleset_id", 2)));
        when(http.request(github, "GET", "/repos/skizzay/slickflow/rules/branches/main", "token", null, 200)).thenReturn(rules);
        when(http.request(github, "GET", "/repos/skizzay/slickflow/rulesets/1", "token", null, 200)).thenReturn(review);
        when(http.request(github, "GET", "/repos/skizzay/slickflow/rulesets/2", "token", null, 200)).thenReturn(merge);
        when(http.request(github, "GET", "/repos/skizzay/slickflow/contents/.github/CODEOWNERS?ref=main", "token", null, 200))
                .thenReturn(json.valueToTree(Map.of("content", Base64.getEncoder().encodeToString(
                        Files.readAllBytes(root.resolve(".github/CODEOWNERS"))))));
        new OwnerGuard(http, new PrivateFiles(), new AuthoringProperties()).verify("token", "main");
        ((ObjectNode) merge.path("bypass_actors").get(0)).put("actor_type", "Integration");
        assertThrows(IllegalStateException.class, () -> new OwnerGuard(http, new PrivateFiles(), new AuthoringProperties()).verify("token", "main"));
    }

    @Test
    void enrollmentCreatesExactPolicyAndProtectedBootstrapWithoutReadingAppKey() throws Exception {
        var properties = new AuthoringProperties();
        properties.setOpenbaoOrigin(bao.toString());
        properties.setBootstrapDirectory(directory.resolve("new-enrollment").toString());
        when(http.request(bao, "GET", "/v1/auth/token/lookup-self", "owner-session", null, 200))
                .thenReturn(json.readTree("{\"data\":{\"policies\":[\"admin\"]}}"));
        for (String path : new String[]{"/v1/sys/policies/acl/slickflow-developer-authoring",
                "/v1/auth/approle/role/slickflow-developer-authoring"}) {
            when(http.request(bao, "GET", path, "owner-session", null, 0)).thenReturn(MissingNode.getInstance());
        }
        when(http.request(bao, "GET", "/v1/auth/approle/role/slickflow-developer-authoring/role-id", "owner-session", null, 200))
                .thenReturn(json.readTree("{\"data\":{\"role_id\":\"synthetic-role\"}}"));
        when(http.request(bao, "POST", "/v1/auth/approle/role/slickflow-developer-authoring/secret-id", "owner-session", Map.of(), 200))
                .thenReturn(json.readTree("{\"data\":{\"secret_id\":\"synthetic-secret\",\"secret_id_accessor\":\"synthetic-accessor\"}}"));
        new AppRoleEnrollment(http, new PrivateFiles(), properties).enroll("owner-session");
        assertEquals("synthetic-secret", new PrivateFiles().read(Path.of(properties.getBootstrapDirectory()).resolve("secret-id")));
        verify(http, never()).request(eq(bao), eq("GET"), eq("/v1/secret/data/apps/slickflow/github-apps/developer"),
                anyString(), any(), anyInt());
    }

    @Test
    void hiddenBypassEvidenceRequiresPrivateMatchingSnapshotAndRejectsRevisionChange() throws Exception {
        var properties = bootstrap();
        var current = json.readTree("""
                {"id":2,"enforcement":"active","updated_at":"2026-12-27T12:00:00Z",
                "conditions":{},"rules":[],"source":"skizzay/slickflow","source_type":"Repository"}
                """);
        var expected = current.deepCopy();
        ((ObjectNode) expected).put("updated_at", "2026-12-27T07:00:00-05:00");
        ((ObjectNode) expected).set("bypass_actors", json.valueToTree(new Object[]{Map.of(
                "actor_id", 5, "actor_type", "RepositoryRole", "bypass_mode", "always")}));
        var review = json.readTree("""
                {"enforcement":"active","bypass_actors":[]}
                """);
        var rules = json.readTree("""
                [{"type":"update","ruleset_id":2},
                {"type":"pull_request","ruleset_id":1,"parameters":{"required_approving_review_count":1,
                "require_code_owner_review":true,"dismiss_stale_reviews_on_push":true,"require_last_push_approval":true,"required_review_thread_resolution":true}}]
                """);
        when(http.request(github, "GET", "/repos/skizzay/slickflow/rules/branches/main", "token", null, 200)).thenReturn(rules);
        when(http.request(github, "GET", "/repos/skizzay/slickflow/rulesets/2", "token", null, 200)).thenReturn(current);
        when(http.request(github, "GET", "/repos/skizzay/slickflow/rulesets/1", "token", null, 200)).thenReturn(review);
        when(http.request(github, "GET", "/repos/skizzay/slickflow/contents/.github/CODEOWNERS?ref=main", "token", null, 200))
                .thenReturn(json.valueToTree(Map.of("content", Base64.getEncoder().encodeToString("* @skizzay".getBytes()))));
        var guard = new OwnerGuard(http, new PrivateFiles(), properties);
        assertThrows(IllegalStateException.class, () -> guard.verify("token", "main"));
        new PrivateFiles().write(directory.resolve("owner-rules.json"), json.writeValueAsString(Map.of(
                "repository", "skizzay/slickflow", "rulesets", Map.of("2", expected))));
        guard.verify("token", "main");
        ((ObjectNode) current).put("updated_at", "2026-12-27T12:00:01Z");
        assertThrows(IllegalStateException.class, () -> guard.verify("token", "main"));
    }

    @Test
    void readyReportsUnconfirmedCopilotWithoutClaimingReviewSuccess() throws Exception {
        var guard = mock(OwnerGuard.class);
        when(http.request(github, "GET", "/repos/skizzay/slickflow/pulls/1", "token", null, 200))
                .thenReturn(json.readTree("""
                {"head":{"ref":"feature/129-175-authoring"},"base":{"ref":"epic/129"},
                "state":"open","user":{"type":"Bot"},"draft":false}
                """));
        when(http.request(eq(github), eq("POST"), eq("/graphql"), eq("token"), any(), eq(200)))
                .thenReturn(json.readTree("{\"data\":{\"repository\":{\"pullRequest\":{\"reviewRequests\":{\"nodes\":[]}}}}}"));
        JsonNode request = json.valueToTree(Map.of("base", "epic/129", "branch", "feature/129-175-authoring", "number", 1));
        Exception error = assertThrows(IllegalStateException.class,
                () -> new GitHubAuthor(http, guard).execute("ready", request, "token"));
        assertTrue(error.getMessage().contains("Copilot request was not confirmed"));
    }

    private AuthoringProperties bootstrap() throws Exception {
        Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
        PrivateFiles files = new PrivateFiles();
        files.write(directory.resolve("role-id"), "synthetic-role");
        files.write(directory.resolve("secret-id"), "synthetic-secret");
        AuthoringProperties properties = new AuthoringProperties();
        properties.setOpenbaoOrigin(bao.toString());
        properties.setBootstrapDirectory(directory.toString());
        return properties;
    }
}
