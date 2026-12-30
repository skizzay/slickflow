package ai.slickflow.agent.model.adapter.out.inference;

import ai.slickflow.agent.model.application.port.out.DeploymentManifests;
import ai.slickflow.agent.model.application.port.out.InferenceGateway;
import ai.slickflow.agent.model.application.port.out.SecretResolver;
import ai.slickflow.agent.model.domain.InferenceState.ArgumentType;
import ai.slickflow.agent.model.domain.InferenceState.Completion;
import ai.slickflow.agent.model.domain.InferenceState.Message;
import ai.slickflow.agent.model.domain.InferenceState.QualificationReport;
import ai.slickflow.agent.model.domain.InferenceState.Request;
import ai.slickflow.agent.model.domain.InferenceState.Role;
import ai.slickflow.agent.model.domain.InferenceState.ToolCall;
import ai.slickflow.agent.model.domain.InferenceState.ToolDefinition;
import ai.slickflow.agent.model.domain.InferenceState.Usage;
import ai.slickflow.agent.model.domain.ModelDigests;
import ai.slickflow.agent.model.domain.ModelFailure;
import ai.slickflow.agent.model.domain.ModelFailure.Code;
import ai.slickflow.agent.model.domain.ModelPolicy;
import ai.slickflow.agent.model.domain.ModelProfile;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Non-streaming, bounded inference only. This adapter never dispatches tools or grants approval. */
public final class HttpInferenceGateway implements InferenceGateway {
    private static final String QUALIFIED = "QUALIFIED";
    private static final String PROBE_TOOL = "qualification_echo";
    private final Map<String, URI> routes;
    private final DeploymentManifests manifests;
    private final SecretResolver secrets;
    private final HttpClient client;
    private final JsonMapper json;
    private final Map<String, Capacity> capacities = new ConcurrentHashMap<>();

    public HttpInferenceGateway(Map<String, URI> routes, DeploymentManifests manifests, SecretResolver secrets) {
        this.routes = Map.copyOf(routes);
        this.routes.values().forEach(HttpInferenceGateway::validateEndpoint);
        this.manifests = manifests;
        this.secrets = secrets;
        client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(5)).build();
        var factory = JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(32)
                        .maxStringLength(1_048_576).maxNumberLength(128).build()).build();
        json = JsonMapper.builder(factory).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    }

    /** Concrete protocol compatibility belongs to this adapter, not the agent core. */
    public static void requireSupported(ModelProfile profile) {
        if (profile == null || !"openai-chat-v1".equals(profile.identity().toolAdapterVersion()))
            throw failure(Code.INCOMPATIBLE);
    }

    @Override
    public Completion complete(ModelProfile profile, Request request) {
        if (profile == null || request == null) throw failure(Code.INVALID_REQUEST);
        return exchange(profile, request, true, null);
    }

    @Override
    public QualificationReport qualify(ModelProfile profile) {
        if (profile == null) throw failure(Code.INVALID_REQUEST);
        var conversation = new Request(List.of(new Message(Role.USER, "Reply with exactly QUALIFIED.")),
                List.of(), false);
        if (!QUALIFIED.equals(exchange(profile, conversation, false, null).content().trim()))
            throw failure(Code.INCOMPATIBLE);

        boolean tools = false;
        if (profile.capabilities().toolCalling()) {
            var tool = new ToolDefinition(PROBE_TOOL, "Return the supplied qualification-only value.",
                    Map.of("value", ArgumentType.STRING), Set.of("value"));
            var request = new Request(List.of(new Message(Role.USER,
                    "Call qualification_echo with value equal to qualification-only.")), List.of(tool), false);
            var result = exchange(profile, request, false, PROBE_TOOL);
            if (result.toolCalls().size() != 1
                    || !"qualification-only".equals(result.toolCalls().getFirst().arguments().get("value")))
                throw failure(Code.INCOMPATIBLE);
            tools = true;
        }
        boolean object = false;
        if (profile.capabilities().jsonObject()) {
            var request = new Request(List.of(new Message(Role.USER,
                    "Return exactly a JSON object with one property named qualified whose boolean value is true.")),
                    List.of(), true);
            var result = exchange(profile, request, false, null);
            var node = parse(result.content());
            if (node.size() != 1 || !node.path("qualified").isBoolean() || !node.path("qualified").booleanValue())
                throw failure(Code.INCOMPATIBLE);
            object = true;
        }
        var endpoint = endpoint(profile, false);
        return new QualificationReport(profile.id(), profile.fingerprint(),
                ModelDigests.sha256(endpoint.toASCIIString()), true, tools, object);
    }

    private Completion exchange(ModelProfile profile, Request request, boolean requireApproval, String forcedTool) {
        var endpoint = endpoint(profile, requireApproval);
        validateRequest(profile, request);
        var capacity = capacities.compute(capacityKey(endpoint), (key, existing) -> {
            if (existing != null && existing.limit() != profile.limits().concurrency())
                throw failure(Code.INCOMPATIBLE);
            return existing == null ? new Capacity(profile.limits().concurrency()) : existing;
        });
        if (!capacity.slots().tryAcquire()) throw failure(Code.OVERLOADED);
        try {
            long started = System.nanoTime();
            long limit = TimeUnit.MILLISECONDS.toNanos(profile.limits().timeoutMillis());
            if (request.deadlineNanos().isPresent())
                limit = Math.min(limit, request.deadlineNanos().getAsLong() - started);
            if (limit <= 0) throw failure(Code.DEADLINE);
            long deadline = started + limit;
            var body = encode(profile, request, forcedTool);
            if (body.length > profile.limits().maxRequestBytes()) throw failure(Code.INVALID_REQUEST);
            var builder = HttpRequest.newBuilder(endpoint.resolve("/v1/chat/completions"))
                    .timeout(Duration.ofNanos(limit))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body));
            if (!profile.secretReference().isEmpty()) {
                var token = resolveSecret(profile.secretReference());
                builder.header("Authorization", "Bearer " + token);
            }
            if (deadline - System.nanoTime() <= 0) throw failure(Code.DEADLINE);
            var subscriber = new BoundedBody(profile.limits().maxResponseBytes());
            var pending = client.sendAsync(builder.build(), info -> subscriber);
            try {
                var response = pending.get(Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                if (deadline - System.nanoTime() <= 0) throw failure(Code.TIMEOUT);
                if (response.statusCode() != 200) throw failure(Code.UNAVAILABLE);
                var contentType = response.headers().firstValue("Content-Type").orElse("");
                if (!contentType.split(";", 2)[0].trim().equalsIgnoreCase("application/json"))
                    throw failure(Code.MALFORMED_OUTPUT);
                var completion = decode(profile, request, response.body());
                if (deadline - System.nanoTime() <= 0) throw failure(Code.TIMEOUT);
                return completion;
            } catch (TimeoutException timedOut) {
                throw failure(Code.TIMEOUT);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw failure(Code.UNAVAILABLE);
            } catch (ExecutionException failed) {
                if (failed.getCause() instanceof ModelFailure modelFailure) throw modelFailure;
                if (failed.getCause() instanceof HttpTimeoutException) throw failure(Code.TIMEOUT);
                throw failure(Code.UNAVAILABLE);
            } finally {
                subscriber.cancel();
                pending.cancel(true);
            }
        } catch (ModelFailure known) {
            throw known;
        } catch (RuntimeException unavailable) {
            throw failure(Code.UNAVAILABLE);
        } finally {
            capacity.slots().release();
        }
    }

    private URI endpoint(ModelProfile profile, boolean requireApproval) {
        requireSupported(profile);
        try {
            var route = routes.get(profile.endpointAlias());
            if (route == null) throw failure(Code.NOT_FOUND);
            var manifest = manifests.find(profile.id()).orElseThrow(() -> failure(Code.UNQUALIFIED));
            ModelPolicy.require(profile, manifest, requireApproval);
            if (!ModelDigests.sha256(route.toASCIIString()).equals(manifest.endpointFingerprint()))
                throw failure(Code.INCOMPATIBLE);
            return route;
        } catch (ModelFailure known) {
            throw known;
        } catch (RuntimeException unavailable) {
            throw failure(Code.PREFLIGHT_UNAVAILABLE);
        }
    }

    private byte[] encode(ModelProfile profile, Request request, String forcedTool) {
        var body = new LinkedHashMap<String, Object>();
        body.put("model", profile.identity().servedModel());
        body.put("messages", request.messages().stream().map(message -> Map.of(
                "role", message.role().name().toLowerCase(Locale.ROOT), "content", message.content())).toList());
        body.put("stream", false);
        body.put("n", 1);
        body.put("max_tokens", profile.limits().maxOutputTokens());
        body.put("temperature", profile.generation().temperature());
        body.put("top_p", profile.generation().topP());
        body.put("seed", profile.generation().seed());
        body.put("stop", profile.generation().stop());
        body.put("reasoning_format", "auto");
        if (!request.tools().isEmpty()) {
            body.put("parallel_tool_calls", false);
            body.put("tools", request.tools().stream().map(tool -> Map.of("type", "function", "function", Map.of(
                    "name", tool.name(), "description", tool.description(), "parameters", parameters(tool)))).toList());
            body.put("tool_choice", forcedTool == null ? "auto" : Map.of("type", "function", "function", Map.of("name", forcedTool)));
        }
        if (request.jsonObject()) body.put("response_format", Map.of("type", "json_object"));
        try {
            return json.writeValueAsBytes(body);
        } catch (RuntimeException invalid) {
            throw failure(Code.INVALID_REQUEST);
        }
    }

    private Map<String, Object> parameters(ToolDefinition tool) {
        var properties = new LinkedHashMap<String, Object>();
        tool.properties().forEach((name, type) -> properties.put(name, Map.of("type", type.name().toLowerCase(Locale.ROOT))));
        return Map.of("type", "object", "properties", properties, "required", tool.required().stream().sorted().toList(),
                "additionalProperties", false);
    }

    private Completion decode(ModelProfile profile, Request request, byte[] bytes) {
        final JsonNode root;
        try { root = json.readTree(bytes); }
        catch (RuntimeException malformed) { throw failure(Code.MALFORMED_OUTPUT); }
        if (root == null || !root.isObject() || !profile.identity().servedModel().equals(text(root.get("model"))))
            throw failure(Code.MALFORMED_OUTPUT);
        var choices = root.path("choices");
        if (!choices.isArray() || choices.size() != 1) throw failure(Code.MALFORMED_OUTPUT);
        var choice = choices.get(0);
        var message = choice.path("message");
        if (!message.isObject() || !"assistant".equals(text(message.get("role")))) throw failure(Code.MALFORMED_OUTPUT);
        var finish = text(choice.get("finish_reason"));
        if ("length".equals(finish)) throw failure(Code.TOKEN_LIMIT);
        if (!"stop".equals(finish) && !"tool_calls".equals(finish)) throw failure(Code.MALFORMED_OUTPUT);
        var contentNode = message.get("content");
        String content = contentNode == null || contentNode.isNull() ? "" : text(contentNode);
        var toolCalls = decodeTools(message.get("tool_calls"), request.tools());
        if (toolCalls.isEmpty() == "tool_calls".equals(finish)) throw failure(Code.MALFORMED_OUTPUT);
        if (toolCalls.isEmpty() && content.isBlank()) throw failure(Code.MALFORMED_OUTPUT);
        if (request.jsonObject() && (!toolCalls.isEmpty() || !parse(content).isObject()))
            throw failure(Code.MALFORMED_OUTPUT);
        var usageNode = root.path("usage");
        long prompt = count(usageNode.get("prompt_tokens"));
        long completion = count(usageNode.get("completion_tokens"));
        if (completion > profile.limits().maxOutputTokens()
                || prompt > profile.limits().contextTokens()
                || completion > profile.limits().contextTokens() - prompt)
            throw failure(Code.TOKEN_LIMIT);
        // Deliberately never copy reasoning/reasoning_content or unknown provider fields.
        try { return new Completion(content, toolCalls, new Usage(prompt, completion)); }
        catch (ModelFailure malformed) { throw failure(Code.MALFORMED_OUTPUT); }
    }

    private List<ToolCall> decodeTools(JsonNode calls, List<ToolDefinition> definitions) {
        if (calls == null || calls.isNull()) return List.of();
        if (!calls.isArray() || calls.size() > 1) throw failure(Code.MALFORMED_OUTPUT);
        var result = new ArrayList<ToolCall>();
        for (var call : calls) {
            var id = text(call.get("id"));
            if (!id.matches("[A-Za-z0-9_-]{1,128}") || !"function".equals(text(call.get("type"))))
                throw failure(Code.MALFORMED_OUTPUT);
            var function = call.path("function");
            var name = text(function.get("name"));
            var definition = definitions.stream().filter(tool -> tool.name().equals(name)).findFirst()
                    .orElseThrow(() -> failure(Code.MALFORMED_OUTPUT));
            var arguments = parse(text(function.get("arguments")));
            if (!arguments.isObject()) throw failure(Code.MALFORMED_OUTPUT);
            var values = new LinkedHashMap<String, Object>();
            for (var entry : arguments.properties()) {
                var type = definition.properties().get(entry.getKey());
                if (type == null) throw failure(Code.MALFORMED_OUTPUT);
                values.put(entry.getKey(), argument(entry.getValue(), type));
            }
            if (!values.keySet().containsAll(definition.required())) throw failure(Code.MALFORMED_OUTPUT);
            result.add(new ToolCall(id, name, Map.copyOf(values)));
        }
        return List.copyOf(result);
    }

    private static Object argument(JsonNode value, ArgumentType type) {
        return switch (type) {
            case STRING -> {
                if (!value.isTextual() || value.stringValue().length() > 16384) throw failure(Code.MALFORMED_OUTPUT);
                yield value.stringValue();
            }
            case INTEGER -> {
                if (!value.isIntegralNumber() || !value.canConvertToLong()) throw failure(Code.MALFORMED_OUTPUT);
                yield value.longValue();
            }
            case NUMBER -> {
                if (!value.isNumber() || !Double.isFinite(value.doubleValue())) throw failure(Code.MALFORMED_OUTPUT);
                yield value.decimalValue();
            }
            case BOOLEAN -> {
                if (!value.isBoolean()) throw failure(Code.MALFORMED_OUTPUT);
                yield value.booleanValue();
            }
        };
    }

    private JsonNode parse(String value) {
        try {
            var result = json.readTree(value);
            if (result == null || result.isMissingNode()) throw failure(Code.MALFORMED_OUTPUT);
            return result;
        } catch (RuntimeException invalid) {
            throw failure(Code.MALFORMED_OUTPUT);
        }
    }

    private static String text(JsonNode node) {
        if (node == null || !node.isTextual()) throw failure(Code.MALFORMED_OUTPUT);
        return node.stringValue();
    }

    private static long count(JsonNode node) {
        if (node == null || !node.isIntegralNumber() || !node.canConvertToLong() || node.longValue() < 0)
            throw failure(Code.MALFORMED_OUTPUT);
        return node.longValue();
    }

    private static void validateRequest(ModelProfile profile, Request request) {
        if (request.messages().isEmpty() || request.messages().size() > 64
                || request.tools().size() > 16 || (request.jsonObject() && !request.tools().isEmpty()))
            throw failure(Code.INVALID_REQUEST);
        if ((!request.tools().isEmpty() && !profile.capabilities().toolCalling())
                || (request.jsonObject() && !profile.capabilities().jsonObject()))
            throw failure(Code.INCOMPATIBLE);
        var names = new HashSet<String>();
        for (var tool : request.tools()) {
            if (!names.add(tool.name()) || !tool.name().matches("[A-Za-z_][A-Za-z0-9_]{0,63}")
                    || tool.properties().size() > 32 || !tool.properties().keySet().containsAll(tool.required()))
                throw failure(Code.INVALID_REQUEST);
        }
    }

    private String resolveSecret(String reference) {
        final String secret;
        try {
            secret = secrets.resolve(reference);
        } catch (RuntimeException unavailable) {
            throw failure(Code.PREFLIGHT_UNAVAILABLE);
        }
        if (secret == null || secret.isBlank() || secret.length() > 8192
                || secret.chars().anyMatch(character -> character < 33 || character > 126))
            throw failure(Code.PREFLIGHT_UNAVAILABLE);
        return secret;
    }

    private static void validateEndpoint(URI uri) {
        var host = uri.getHost();
        boolean loopback = "localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host) || "[::1]".equals(host);
        if (host == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
                || (uri.getRawPath() != null && !uri.getRawPath().isEmpty() && !"/".equals(uri.getRawPath()))
                || !("https".equals(uri.getScheme()) || ("http".equals(uri.getScheme()) && loopback)))
            throw failure(Code.INVALID_REQUEST);
    }

    private static String capacityKey(URI uri) {
        int port = uri.getPort() == -1 ? ("https".equals(uri.getScheme()) ? 443 : 80) : uri.getPort();
        return uri.getScheme() + "://" + uri.getHost().toLowerCase(Locale.ROOT) + ":" + port;
    }

    private static ModelFailure failure(Code code) { return new ModelFailure(code); }

    private record Capacity(int limit, Semaphore slots) {
        private Capacity(int limit) { this(limit, new Semaphore(limit)); }
    }

    private static final class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final int maximum;
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private final CompletableFuture<byte[]> result = new CompletableFuture<>();
        private volatile Flow.Subscription subscription;

        private BoundedBody(int maximum) { this.maximum = maximum; }
        @Override public CompletableFuture<byte[]> getBody() { return result; }
        @Override public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            subscription.request(1);
        }
        @Override public void onNext(List<ByteBuffer> chunks) {
            for (var chunk : chunks) {
                if (chunk.remaining() > maximum - bytes.size()) {
                    result.completeExceptionally(failure(Code.RESPONSE_LIMIT));
                    cancel();
                    return;
                }
                var part = new byte[chunk.remaining()];
                chunk.get(part);
                bytes.writeBytes(part);
            }
            subscription.request(1);
        }
        @Override public void onError(Throwable error) {
            result.completeExceptionally(failure(error instanceof HttpTimeoutException ? Code.TIMEOUT : Code.UNAVAILABLE));
        }
        @Override public void onComplete() { result.complete(bytes.toByteArray()); }
        private void cancel() { if (subscription != null) subscription.cancel(); }
    }
}
