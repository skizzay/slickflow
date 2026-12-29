package ai.slickflow.agent;

import ai.slickflow.agent.model.adapter.out.registry.TrustedYamlRegistry;
import ai.slickflow.agent.model.domain.DeploymentManifest;
import ai.slickflow.agent.model.domain.ModelDigests;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.yaml.snakeyaml.Yaml;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.assertThat;

class ModelQualifierTest {
    private static final String PROFILE_ID = "00000000-0000-0000-0000-000000000183";
    @TempDir Path directory;

    @Test
    void inspectionRequiresNoDeploymentApprovalOrLiveServerAndCannotApproveAProfile() throws Exception {
        // Arrange
        var registry = directory.resolve("registry.yaml");
        try (var input = getClass().getResourceAsStream("/model/trusted-registry-fixture.yaml")) {
            Files.copy(input, registry);
        }
        var output = new ByteArrayOutputStream();
        var errors = new ByteArrayOutputStream();
        var before = Files.readString(registry);
        var profile = new TrustedYamlRegistry(registry, false).profiles().getFirst();
        var args = new String[] {"--inspect", "--registry", registry.toString(), "--profile", PROFILE_ID};

        // Act
        int status = ModelQualifier.run(args, Map.of(), new PrintStream(output), new PrintStream(errors));
        var report = new JsonMapper().readTree(output.toString(StandardCharsets.UTF_8));

        // Assert
        assertThat(status).isZero();
        assertThat(errors.toString(StandardCharsets.UTF_8)).isEmpty();
        assertThat(report.path("approved").booleanValue()).isFalse();
        assertThat(report.path("fingerprint").stringValue()).isEqualTo(profile.fingerprint());
        assertThat(Files.readString(registry)).isEqualTo(before);
    }

    @Test
    void explicitProbeAgainstAnIsolatedFixtureProducesEvidenceButLeavesApprovalUnchanged() throws Exception {
        // Arrange
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var executor = Executors.newCachedThreadPool();
        server.setExecutor(executor);
        var calls = new AtomicInteger();
        var json = new JsonMapper();
        server.createContext("/v1/chat/completions", exchange -> {
            calls.incrementAndGet();
            String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String content = request.contains("response_format") ? "{\"qualified\":true}" : "QUALIFIED";
            var body = json.writeValueAsBytes(Map.of("model", "fixture-model", "choices", List.of(Map.of(
                    "finish_reason", "stop", "message", Map.of("role", "assistant", "content", content))),
                    "usage", Map.of("prompt_tokens", 10, "completion_tokens", 3)));
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            var endpoint = "http://127.0.0.1:" + server.getAddress().getPort();
            var registry = directory.resolve("probe.yaml");
            Map<String, Object> tree;
            try (var input = getClass().getResourceAsStream("/model/trusted-registry-fixture.yaml")) {
                tree = new Yaml().load(input);
            }
            tree.put("endpoints", Map.of("fixture", endpoint));
            Files.writeString(registry, json.writeValueAsString(tree));
            var profile = new TrustedYamlRegistry(registry, true).profiles().getFirst();
            var manifest = new DeploymentManifest(profile.id(), profile.fingerprint(), profile.endpointAlias(),
                    ModelDigests.sha256(endpoint), profile.identity(), profile.capabilities(), false, "");
            var manifestTree = json.readValue(json.writeValueAsString(manifest), new TypeReference<Map<String, Object>>() {});
            tree.put("deployments", List.of(manifestTree));
            Files.writeString(registry, json.writeValueAsString(tree));
            var before = Files.readString(registry);
            var output = new ByteArrayOutputStream();
            var errors = new ByteArrayOutputStream();
            var args = new String[] {"--acknowledge-live-inference", "--registry", registry.toString(), "--profile", PROFILE_ID};

            // Act
            int status = ModelQualifier.run(args, Map.of("SLICKFLOW_AGENT_MODELS_ALLOW_HTTP_LOOPBACK", "true"),
                    new PrintStream(output), new PrintStream(errors));
            var report = json.readTree(output.toString(StandardCharsets.UTF_8));

            // Assert
            assertThat(status).isZero();
            assertThat(errors.toString(StandardCharsets.UTF_8)).isEmpty();
            assertThat(report.path("conversation").booleanValue()).isTrue();
            assertThat(report.path("jsonObject").booleanValue()).isTrue();
            assertThat(report.path("tools").booleanValue()).isFalse();
            assertThat(report.has("approved")).isFalse();
            assertThat(report.path("fingerprint").stringValue()).isEqualTo(profile.fingerprint());
            assertThat(calls.get()).isEqualTo(2);
            assertThat(Files.readString(registry)).isEqualTo(before);
            assertThat(new TrustedYamlRegistry(registry, true).find(profile.id()).orElseThrow().approved()).isFalse();
        } finally {
            server.stop(0);
            executor.shutdownNow();
        }
    }

    @Test
    void missingAcknowledgementOrInvalidArgumentsCannotStartInference() {
        // Arrange
        var output = new ByteArrayOutputStream();
        var errors = new ByteArrayOutputStream();
        var args = new String[] {"--run", "--registry", "/private-fixture-path", "--profile", PROFILE_ID};

        // Act
        int status = ModelQualifier.run(args, Map.of(), new PrintStream(output), new PrintStream(errors));

        // Assert
        assertThat(status).isEqualTo(2);
        assertThat(output.toString(StandardCharsets.UTF_8)).isEmpty();
        assertThat(errors.toString(StandardCharsets.UTF_8)).doesNotContain("private-fixture-path");
    }
}
