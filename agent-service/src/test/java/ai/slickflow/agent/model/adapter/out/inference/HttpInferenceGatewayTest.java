package ai.slickflow.agent.model.adapter.out.inference;

import ai.slickflow.agent.model.application.port.out.DeploymentManifests;
import ai.slickflow.agent.model.application.port.out.SecretResolver;
import ai.slickflow.agent.model.domain.DeploymentManifest;
import ai.slickflow.agent.model.domain.InferenceState.ArgumentType;
import ai.slickflow.agent.model.domain.InferenceState.Message;
import ai.slickflow.agent.model.domain.InferenceState.Request;
import ai.slickflow.agent.model.domain.InferenceState.Role;
import ai.slickflow.agent.model.domain.InferenceState.ToolDefinition;
import ai.slickflow.agent.model.domain.ModelDigests;
import ai.slickflow.agent.model.domain.ModelFailure;
import ai.slickflow.agent.model.domain.ModelFailure.Code;
import ai.slickflow.agent.model.domain.ModelProfile;
import ai.slickflow.agent.model.domain.ModelProfile.Capabilities;
import ai.slickflow.agent.model.domain.ModelProfile.Generation;
import ai.slickflow.agent.model.domain.ModelProfile.Identity;
import ai.slickflow.agent.model.domain.ModelProfile.Limits;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** JDK loopback fixture only; a passing fixture is not a qualified llama.cpp deployment. */
@ExtendWith(MockitoExtension.class)
class HttpInferenceGatewayTest {
    private static final String SECRET_REFERENCE = "SLICKFLOW_AGENT_INFERENCE_FIXTURE";
    private final JsonMapper json = new JsonMapper();
    private final AtomicInteger requests = new AtomicInteger();
    private final AtomicReference<Responder> responder = new AtomicReference<>();
    private final List<JsonNode> bodies = new ArrayList<>();
    private final List<String> paths = new ArrayList<>();
    @Mock private DeploymentManifests manifests;
    @Mock private SecretResolver secrets;
    private HttpServer server;
    private ExecutorService executor;
    private URI endpoint;

    @BeforeEach
    void startIsolatedLoopbackFixture() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        executor = Executors.newCachedThreadPool();
        server.setExecutor(executor);
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            synchronized (bodies) {
                paths.add(exchange.getRequestURI().getPath());
                bodies.add(json.readTree(exchange.getRequestBody().readAllBytes()));
            }
            try { responder.get().respond(exchange); }
            catch (IOException cancelledClient) { exchange.close(); }
        });
        server.start();
        endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    @AfterEach
    void stopFixture() {
        server.stop(0);
        executor.shutdownNow();
    }

    @Test
    void sendsOnlyPinnedModelSettingsAndIgnoresPrivateReasoningFields() {
        // Arrange
        var profile = profile(true, true, limits(8192, 8192, 1, 5000), SECRET_REFERENCE);
        approve(profile, true);
        when(secrets.resolve(SECRET_REFERENCE)).thenReturn("fixture-token-only");
        var authorization = new AtomicReference<String>();
        responder.set(exchange -> {
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            respond(exchange, 200, completion("ready"));
        });

        // Act
        var result = gateway().complete(profile, request(false));

        // Assert
        assertThat(result.content()).isEqualTo("ready");
        assertThat(result.toString()).doesNotContain("private-reasoning", "fixture-token-only");
        assertThat(result.usage().promptTokens()).isEqualTo(8);
        assertThat(result.usage().completionTokens()).isEqualTo(4);
        assertThat(authorization.get()).isEqualTo("Bearer fixture-token-only");
        assertThat(requests.get()).isEqualTo(1);
        assertThat(paths).containsExactly("/v1/chat/completions");
        var body = bodies.getFirst();
        assertThat(body.path("model").stringValue()).isEqualTo(profile.identity().servedModel());
        assertThat(body.path("max_tokens").intValue()).isEqualTo(profile.limits().maxOutputTokens());
        assertThat(body.path("stream").booleanValue()).isFalse();
        assertThat(body.path("temperature").doubleValue()).isZero();
        assertThat(body.toString()).doesNotContain(SECRET_REFERENCE, "fixture-token-only");
    }

    @Test
    void missingApprovalOrMismatchedEndpointNeverReadsSecretsOrSendsTraffic() {
        // Arrange
        var profile = profile(false, false, limits(8192, 8192, 1, 5000), SECRET_REFERENCE);
        approve(profile, false);
        var gateway = gateway();

        // Act
        var unapproved = catchThrowable(() -> gateway.complete(profile, request(false)));
        when(manifests.find(profile.id())).thenReturn(Optional.of(new DeploymentManifest(profile.id(),
                profile.fingerprint(), profile.endpointAlias(), "f".repeat(64), profile.identity(),
                profile.capabilities(), true, "fixture-evidence")));
        var drifted = catchThrowable(() -> gateway.complete(profile, request(false)));

        // Assert
        assertCode(unapproved, Code.UNQUALIFIED);
        assertCode(drifted, Code.INCOMPATIBLE);
        assertThat(requests.get()).isZero();
        verifyNoInteractions(secrets);
    }

    @Test
    void rejectsUnknownRouteAndUnavailableManifestWithoutFallback() {
        // Arrange
        var profile = profile(false, false, limits(8192, 8192, 1, 5000), "");
        var unknownRoute = new HttpInferenceGateway(Map.of(), manifests, secrets);
        when(manifests.find(profile.id())).thenReturn(Optional.empty());

        // Act
        var routeFailure = catchThrowable(() -> unknownRoute.complete(profile, request(false)));
        var manifestFailure = catchThrowable(() -> gateway().complete(profile, request(false)));

        // Assert
        assertCode(routeFailure, Code.NOT_FOUND);
        assertCode(manifestFailure, Code.UNQUALIFIED);
        assertThat(requests.get()).isZero();
        verifyNoInteractions(secrets);
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://example.invalid", "file:///tmp/model", "https://example.invalid/v1",
            "https://user:password@example.invalid", "https://example.invalid?redirect=other", "https://example.invalid#fragment"})
    void rejectsUnsafeAdministratorRoutes(String route) {
        // Arrange
        var routes = Map.of("fixture", URI.create(route));

        // Act
        var failure = catchThrowable(() -> new HttpInferenceGateway(routes, manifests, secrets));

        // Assert
        assertCode(failure, Code.INVALID_REQUEST);
        verifyNoInteractions(manifests, secrets);
    }

    @Test
    void redirectIsNotFollowedAndFailureIsNotRetried() {
        // Arrange
        var profile = profile(false, false, limits(8192, 8192, 1, 5000), "");
        approve(profile, true);
        responder.set(exchange -> {
            exchange.getResponseHeaders().set("Location", endpoint + "/must-not-follow");
            respond(exchange, 302, "fixture redirect");
        });

        // Act
        var failure = catchThrowable(() -> gateway().complete(profile, request(false)));

        // Assert
        assertCode(failure, Code.UNAVAILABLE);
        assertThat(requests.get()).isEqualTo(1);
        assertThat(paths).containsExactly("/v1/chat/completions");
    }

    @Test
    void serverFailureIsSanitizedAndNeverRetried() {
        // Arrange
        var profile = profile(false, false, limits(8192, 8192, 1, 5000), "");
        approve(profile, true);
        responder.set(exchange -> respond(exchange, 503, "private-fixture-server-output"));

        // Act
        var failure = catchThrowable(() -> gateway().complete(profile, request(false)));

        // Assert
        assertThat(failure)
                .isInstanceOf(ModelFailure.class).hasMessage("Model operation failed: UNAVAILABLE").hasNoCause();
        assertThat(requests.get()).isEqualTo(1);
    }

    @Test
    void rejectsRequestAboveByteCapBeforeResolvingSecret() {
        // Arrange
        var profile = profile(false, false, limits(1024, 8192, 1, 5000), SECRET_REFERENCE);
        approve(profile, true);
        var request = new Request(List.of(new Message(Role.USER, "x".repeat(2048))), List.of(), false);

        // Act
        var failure = catchThrowable(() -> gateway().complete(profile, request));

        // Assert
        assertCode(failure, Code.INVALID_REQUEST);
        assertThat(requests.get()).isZero();
        verifyNoInteractions(secrets);
    }

    @Test
    void rejectsChunkedResponseAboveCapAndReleasesCapacity() {
        // Arrange
        var profile = profile(false, false, limits(8192, 1024, 1, 5000), "");
        approve(profile, true);
        responder.set(exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, 0);
            try (var output = exchange.getResponseBody()) { output.write(new byte[2048]); }
        });
        var gateway = gateway();

        // Act
        var failure = catchThrowable(() -> gateway.complete(profile, request(false)));

        responder.set(exchange -> respond(exchange, 200, completion("ready")));
        var recovered = gateway.complete(profile, request(false));

        // Assert
        assertCode(failure, Code.RESPONSE_LIMIT);
        assertThat(recovered.content()).isEqualTo("ready");
        assertThat(requests.get()).isEqualTo(2);
    }

    @Test
    void totalDeadlineCoversAStalledBodyAfterHeadersArrive() {
        // Arrange
        var profile = profile(false, false, limits(8192, 8192, 1, 800), "");
        approve(profile, true);
        var release = new CountDownLatch(1);
        responder.set(exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, 0);
            try (var output = exchange.getResponseBody()) {
                output.write('{'); output.flush();
                await(release);
            }
        });
        var start = System.nanoTime();

        try {
            // Act
            var failure = catchThrowable(() -> gateway().complete(profile, request(false)));

            // Assert
            assertCode(failure, Code.TIMEOUT);
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(4));
            assertThat(requests.get()).isEqualTo(1);
        } finally {
            release.countDown();
        }
    }

    @Test
    void endpointCapacityIsSharedAcrossAliasesAndNeverQueuesAnotherRequest() throws Exception {
        // Arrange
        var profile = profile(false, false, limits(8192, 8192, 1, 5000), "");
        var aliasProfile = new ModelProfile(UUID.randomUUID(), "other", 1, "other", profile.identity(),
                profile.limits(), profile.generation(), profile.capabilities(), "");
        approve(profile, true);
        approve(aliasProfile, true);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        responder.set(exchange -> { entered.countDown(); await(release); respond(exchange, 200, completion("ready")); });
        var gateway = new HttpInferenceGateway(Map.of("fixture", endpoint, "other", endpoint), manifests, secrets);
        try (var calls = Executors.newSingleThreadExecutor()) {
            // Act
            var first = calls.submit(() -> gateway.complete(profile, request(false)));
            try {
                if (!entered.await(3, TimeUnit.SECONDS)) throw new AssertionError("Fixture request did not start");

                var failure = catchThrowable(() -> gateway.complete(aliasProfile, request(false)));

                int activeRequests = requests.get();
                release.countDown();
                var completed = first.get(3, TimeUnit.SECONDS);

                // Assert
                assertCode(failure, Code.OVERLOADED);
                assertThat(activeRequests).isEqualTo(1);
                assertThat(completed.content()).isEqualTo("ready");
            } finally {
                release.countDown();
            }
        }
    }

    @ParameterizedTest
    @MethodSource("invalidResponses")
    void rejectsMalformedIdentitySchemaUsageAndTruncatedOutput(String response) {
        // Arrange
        var profile = profile(true, true, limits(8192, 8192, 1, 5000), "");
        approve(profile, true);
        responder.set(exchange -> respond(exchange, 200, response));

        // Act
        var failure = catchThrowable(() -> gateway().complete(profile, request(false)));

        // Assert
        assertCode(failure, Code.MALFORMED_OUTPUT);
        assertThat(requests.get()).isEqualTo(1);
    }

    @ParameterizedTest
    @MethodSource("exhaustedResponses")
    void distinguishesTokenExhaustionFromMalformedOutput(String response) {
        // Arrange
        var profile = profile(false, false, limits(8192, 8192, 1, 5000), "");
        approve(profile, true);
        responder.set(exchange -> respond(exchange, 200, response));

        // Act
        var failure = catchThrowable(() -> gateway().complete(profile, request(false)));

        // Assert
        assertCode(failure, Code.TOKEN_LIMIT);
    }

    @Test
    void elapsedCallerDeadlinePreventsSendingAnInferenceRequest() {
        // Arrange
        var profile = profile(false, false, limits(8192, 8192, 1, 5000), "");
        approve(profile, true);
        var request = new Request(request(false).messages(), List.of(), false, OptionalLong.of(System.nanoTime()));

        // Act
        var failure = catchThrowable(() -> gateway().complete(profile, request));

        // Assert
        assertCode(failure, Code.DEADLINE);
        assertThat(requests.get()).isZero();
    }

    @Test
    void validatesClosedPrimitiveToolArgumentsAndDoesNotExecuteThem() {
        // Arrange
        var profile = profile(true, false, limits(8192, 8192, 1, 5000), "");
        approve(profile, true);
        var tool = new ToolDefinition("fixture_tool", "fixture schema", Map.of("value", ArgumentType.STRING,
                "count", ArgumentType.INTEGER, "ratio", ArgumentType.NUMBER, "ok", ArgumentType.BOOLEAN),
                Set.of("value", "count", "ratio", "ok"));
        responder.set(exchange -> respond(exchange, 200, toolResponse("fixture_tool",
                "{\"value\":\"fixture\",\"count\":2,\"ratio\":0.5,\"ok\":true}")));

        // Act
        var result = gateway().complete(profile, new Request(List.of(new Message(Role.USER, "Use fixture_tool.")), List.of(tool), false));

        // Assert
        assertThat(result.toolCalls()).hasSize(1);
        assertThat(result.toolCalls().getFirst().name()).isEqualTo("fixture_tool");
        assertThat(result.toolCalls().getFirst().arguments()).containsEntry("count", 2L).containsEntry("ok", true);
        assertThat(bodies.getFirst().path("parallel_tool_calls").booleanValue()).isFalse();
        assertThat(bodies.getFirst().path("tools").get(0).path("function").path("parameters")
                .path("additionalProperties").booleanValue()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"count\":\"2\"}", "{\"count\":true}", "{\"count\":2.5}",
            "{\"count\":null}", "{\"count\":2,\"extra\":1}", "{\"count\":1,\"count\":2}", "[]"})
    void rejectsMissingUnknownDuplicateOrWronglyTypedToolArguments(String arguments) {
        // Arrange
        var profile = profile(true, false, limits(8192, 8192, 1, 5000), "");
        approve(profile, true);
        var tool = new ToolDefinition("fixture_tool", "fixture schema", Map.of("count", ArgumentType.INTEGER), Set.of("count"));
        responder.set(exchange -> respond(exchange, 200, toolResponse("fixture_tool", arguments)));

        // Act
        var failure = catchThrowable(() -> gateway().complete(profile,
                new Request(List.of(new Message(Role.USER, "Use fixture_tool.")), List.of(tool), false)));

        // Assert
        assertCode(failure, Code.MALFORMED_OUTPUT);
    }

    @Test
    void rejectsToolNamesOutsideTheRequestedAllowlist() {
        // Arrange
        var profile = profile(true, false, limits(8192, 8192, 1, 5000), "");
        approve(profile, true);
        responder.set(exchange -> respond(exchange, 200, toolResponse("unlisted_tool", "{}")));

        // Act
        var failure = catchThrowable(() -> gateway().complete(profile, request(false)));

        // Assert
        assertCode(failure, Code.MALFORMED_OUTPUT);
    }

    @Test
    void checksDeclaredCapabilitiesBeforeContactingInference() {
        // Arrange
        var profile = profile(false, false, limits(8192, 8192, 1, 5000), "");
        approve(profile, true);

        // Act
        var failure = catchThrowable(() -> gateway().complete(profile, request(true)));

        // Assert
        assertCode(failure, Code.INCOMPATIBLE);
        assertThat(requests.get()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"[]", "not-json", "true", "{\"ok\":true,\"ok\":false}"})
    void rejectsNonObjectOrDuplicateStructuredOutput(String content) {
        // Arrange
        var profile = profile(false, true, limits(8192, 8192, 1, 5000), "");
        approve(profile, true);
        responder.set(exchange -> respond(exchange, 200, completion(content)));

        // Act
        var failure = catchThrowable(() -> gateway().complete(profile, request(true)));

        // Assert
        assertCode(failure, Code.MALFORMED_OUTPUT);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void qualificationRejectsAValidlyFormattedButWrongCapabilityResponse(boolean wrongToolValue) {
        // Arrange
        var profile = profile(wrongToolValue, !wrongToolValue, limits(8192, 8192, 1, 5000), "");
        approve(profile, false);
        responder.set(exchange -> {
            var body = bodies.getLast();
            var response = body.has("tools") ? toolResponse("qualification_echo", "{\"value\":\"wrong\"}")
                    : completion(body.has("response_format") ? "{\"qualified\":false}" : "QUALIFIED");
            respond(exchange, 200, response);
        });

        // Act
        var failure = catchThrowable(() -> gateway().qualify(profile));

        // Assert
        assertCode(failure, Code.INCOMPATIBLE);
        assertThat(requests.get()).isEqualTo(2);
    }

    @Test
    void profilesWithConflictingCapacityCannotShareTheSameOrigin() {
        // Arrange
        var first = profile(false, false, limits(8192, 8192, 1, 5000), "");
        var incompatible = profile(false, false, limits(8192, 8192, 2, 5000), "");
        approve(first, true);
        approve(incompatible, true);
        responder.set(exchange -> respond(exchange, 200, completion("ready")));
        var gateway = gateway();

        // Act
        var initial = gateway.complete(first, request(false));
        var failure = catchThrowable(() -> gateway.complete(incompatible, request(false)));

        // Assert
        assertThat(initial.content()).isEqualTo("ready");
        assertCode(failure, Code.INCOMPATIBLE);
        assertThat(requests.get()).isEqualTo(1);
    }

    @Test
    void nonJsonProviderBodyIsRejectedEvenWithSuccessfulStatus() {
        // Arrange
        var profile = profile(false, false, limits(8192, 8192, 1, 5000), "");
        approve(profile, true);
        responder.set(exchange -> exchange.sendResponseHeaders(200, -1));

        // Act
        var failure = catchThrowable(() -> gateway().complete(profile, request(false)));

        // Assert
        assertCode(failure, Code.MALFORMED_OUTPUT);
        assertThat(requests.get()).isEqualTo(1);
    }

    @Test
    void qualificationChecksEveryDeclaredCapabilityButCannotApproveTheDeployment() {
        // Arrange
        var profile = profile(true, true, limits(8192, 8192, 1, 5000), "");
        approve(profile, false);
        responder.set(exchange -> {
            var body = bodies.getLast();
            var response = body.has("tools") ? toolResponse("qualification_echo", "{\"value\":\"qualification-only\"}")
                    : completion(body.has("response_format") ? "{\"qualified\":true}" : "QUALIFIED");
            respond(exchange, 200, response);
        });
        var gateway = gateway();

        // Act
        var report = gateway.qualify(profile);
        var failure = catchThrowable(() -> gateway.complete(profile, request(false)));

        // Assert
        assertThat(report.profileId()).isEqualTo(profile.id());
        assertThat(report.fingerprint()).isEqualTo(profile.fingerprint());
        assertThat(report.endpointFingerprint()).isEqualTo(ModelDigests.sha256(endpoint.toASCIIString()));
        assertThat(report.conversation()).isTrue();
        assertThat(report.tools()).isTrue();
        assertThat(report.jsonObject()).isTrue();
        assertThat(requests.get()).isEqualTo(3);
        assertCode(failure, Code.UNQUALIFIED);
        assertThat(requests.get()).isEqualTo(3);
        verifyNoInteractions(secrets);
    }

    @Test
    void failedQualificationNeverReportsAQualifiedCapability() {
        // Arrange
        var profile = profile(false, false, limits(8192, 8192, 1, 5000), "");
        approve(profile, false);
        responder.set(exchange -> respond(exchange, 200, completion("not the requested qualification response")));

        // Act
        var failure = catchThrowable(() -> gateway().qualify(profile));

        // Assert
        assertCode(failure, Code.INCOMPATIBLE);
        assertThat(requests.get()).isEqualTo(1);
    }

    @Test
    void errorBodiesAndSecretResolverExceptionsCannotLeakPrivateValues() {
        // Arrange
        var profile = profile(false, false, limits(8192, 8192, 1, 5000), SECRET_REFERENCE);
        approve(profile, true);
        when(secrets.resolve(SECRET_REFERENCE)).thenThrow(new IllegalStateException("private-fixture-token"));

        // Act
        var failure = catchThrowable(() -> gateway().complete(profile, request(false)));

        // Assert
        assertThat(failure)
                .isInstanceOf(ModelFailure.class).hasMessage("Model operation failed: PREFLIGHT_UNAVAILABLE")
                .hasNoCause();
        assertThat(requests.get()).isZero();
    }

    @Test
    void invalidCredentialIsRejectedBeforeTheProviderReceivesARequest() {
        // Arrange
        var profile = profile(false, false, limits(8192, 8192, 1, 5000), SECRET_REFERENCE);
        approve(profile, true);
        when(secrets.resolve(SECRET_REFERENCE)).thenReturn("invalid credential with spaces");

        // Act
        var failure = catchThrowable(() -> gateway().complete(profile, request(false)));

        // Assert
        assertCode(failure, Code.PREFLIGHT_UNAVAILABLE);
        assertThat(requests.get()).isZero();
    }

    @Test
    void manifestLookupFailureIsSanitizedAndCannotReachTheProvider() {
        // Arrange
        var profile = profile(false, false, limits(8192, 8192, 1, 5000), "");
        when(manifests.find(profile.id())).thenThrow(new IllegalStateException("private fixture detail"));

        // Act
        var failure = catchThrowable(() -> gateway().complete(profile, request(false)));

        // Assert
        assertCode(failure, Code.PREFLIGHT_UNAVAILABLE);
        assertThat(failure).hasNoCause().hasMessage("Model operation failed: PREFLIGHT_UNAVAILABLE");
        assertThat(requests.get()).isZero();
        verifyNoInteractions(secrets);
    }

    @Test
    void unsupportedProtocolBindingFailsBeforeManifestSecretsOrNetworkAccess() {
        // Arrange
        var known = profile(false, false, limits(8192, 8192, 1, 5000), "");
        var identity = known.identity();
        var other = new Identity(identity.servedModel(), identity.ggufSha256(), identity.quantization(),
                identity.adapterSha256(), identity.llamaBuild(), identity.chatTemplateSha256(), "another-contract-v1");
        var profile = new ModelProfile(known.id(), known.key(), known.revision(), known.endpointAlias(), other,
                known.limits(), known.generation(), known.capabilities(), "");

        // Act
        var failure = catchThrowable(() -> gateway().complete(profile, request(false)));

        // Assert
        assertCode(failure, Code.INCOMPATIBLE);
        assertThat(requests.get()).isZero();
        verifyNoInteractions(manifests, secrets);
    }

    private HttpInferenceGateway gateway() {
        return new HttpInferenceGateway(Map.of("fixture", endpoint), manifests, secrets);
    }

    private void approve(ModelProfile profile, boolean approved) {
        when(manifests.find(profile.id())).thenReturn(Optional.of(new DeploymentManifest(profile.id(), profile.fingerprint(),
                profile.endpointAlias(), ModelDigests.sha256(endpoint.toASCIIString()), profile.identity(),
                profile.capabilities(), approved, approved ? "fixture-evidence" : "")));
    }

    private static ModelProfile profile(boolean tools, boolean object, Limits limits, String reference) {
        return new ModelProfile(UUID.randomUUID(), "fixture", 1, "fixture", new Identity("fixture-model", "a".repeat(64),
                "Q4_K_M", List.of(), "fixture-build", "b".repeat(64), "openai-chat-v1"), limits,
                new Generation(0, 1, 1, List.of("fixture-stop")), new Capabilities(tools, object), reference);
    }

    private static Limits limits(int requestBytes, int responseBytes, int concurrency, int timeout) {
        return new Limits(4096, 128, requestBytes, responseBytes, concurrency, timeout);
    }

    private static Request request(boolean jsonObject) {
        return new Request(List.of(new Message(Role.USER, "Fixture question.")), List.of(), jsonObject);
    }

    private static void assertCode(Throwable failure, Code code) {
        assertThat(failure).isInstanceOfSatisfying(ModelFailure.class,
                modelFailure -> assertThat(modelFailure.code()).isEqualTo(code)).hasNoCause();
    }

    private static String completion(String content) {
        return new JsonMapper().writeValueAsString(Map.of("model", "fixture-model", "choices", List.of(Map.of(
                        "finish_reason", "stop", "message", Map.of("role", "assistant", "content", content,
                                "reasoning_content", "private-reasoning-must-not-return"))),
                "usage", Map.of("prompt_tokens", 8, "completion_tokens", 4)));
    }

    private static String toolResponse(String name, String arguments) {
        return new JsonMapper().writeValueAsString(Map.of("model", "fixture-model", "choices", List.of(Map.of(
                        "finish_reason", "tool_calls", "message", Map.of("role", "assistant", "content", "",
                                "tool_calls", List.of(Map.of("id", "call_fixture", "type", "function", "function",
                                        Map.of("name", name, "arguments", arguments)))))),
                "usage", Map.of("prompt_tokens", 8, "completion_tokens", 4)));
    }

    private static Stream<String> invalidResponses() {
        var valid = completion("ready");
        return Stream.of("", "null", "not-json", "{}", valid + "{}", valid.replace("fixture-model", "wrong-model"),
                valid.replace("\"assistant\"", "\"user\""),
                valid.replace("\"prompt_tokens\":8", "\"prompt_tokens\":-1"),
                valid.replace("\"model\":\"fixture-model\"", "\"model\":\"fixture-model\",\"model\":\"fixture-model\""));
    }

    private static Stream<String> exhaustedResponses() {
        var valid = completion("ready");
        return Stream.of(valid.replace("\"stop\"", "\"length\""),
                valid.replace("\"completion_tokens\":4", "\"completion_tokens\":129"),
                valid.replace("\"prompt_tokens\":8", "\"prompt_tokens\":4096"));
    }

    private static void respond(HttpExchange exchange, int status, String response) throws IOException {
        var bytes = response.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var output = exchange.getResponseBody()) { output.write(bytes); }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) throw new AssertionError("Fixture latch timed out");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    @FunctionalInterface
    private interface Responder {
        void respond(HttpExchange exchange) throws IOException;
    }
}
