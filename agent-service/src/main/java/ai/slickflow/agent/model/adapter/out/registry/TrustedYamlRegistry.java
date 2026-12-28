package ai.slickflow.agent.model.adapter.out.registry;

import ai.slickflow.agent.model.application.port.out.DeploymentManifests;
import ai.slickflow.agent.model.application.port.out.RegistrySource;
import ai.slickflow.agent.model.domain.DeploymentManifest;
import ai.slickflow.agent.model.domain.ModelDigests;
import ai.slickflow.agent.model.domain.ModelProfile;
import ai.slickflow.agent.model.domain.ModelProfile.Capabilities;
import ai.slickflow.agent.model.domain.ModelProfile.Generation;
import ai.slickflow.agent.model.domain.ModelProfile.Identity;
import ai.slickflow.agent.model.domain.ModelProfile.Limits;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** Bounded, administrator-owned configuration. No caller-controlled URL or executable is decoded. */
public final class TrustedYamlRegistry implements RegistrySource, DeploymentManifests {
    private static final int MAX_BYTES = 1_048_576;
    private final Map<String, URI> endpoints;
    private final List<ModelProfile> profiles;
    private final Map<UUID, DeploymentManifest> deployments;

    public TrustedYamlRegistry(Path path, boolean allowHttpLoopback) {
        try {
            var options = new LoaderOptions();
            options.setAllowDuplicateKeys(false);
            options.setMaxAliasesForCollections(0);
            options.setNestingDepthLimit(16);
            options.setCodePointLimit(MAX_BYTES);
            byte[] bytes;
            try (var input = Files.newInputStream(path)) {
                bytes = input.readNBytes(MAX_BYTES + 1);
            }
            if (bytes.length > MAX_BYTES) throw invalid();
            Object parsed = new Yaml(new SafeConstructor(options)).load(new String(bytes, StandardCharsets.UTF_8));
            var root = object(parsed, Set.of("endpoints", "profiles", "deployments"));
            endpoints = parseEndpoints(root.get("endpoints"), allowHttpLoopback);
            var decoded = new ArrayList<ModelProfile>();
            var ids = new LinkedHashSet<UUID>();
            var revisions = new LinkedHashSet<String>();
            for (Object value : list(root.get("profiles"), 64)) {
                var profile = profile(value);
                if (!endpoints.containsKey(profile.endpointAlias()) || !ids.add(profile.id())
                        || !revisions.add(profile.key() + ":" + profile.revision())) throw invalid();
                decoded.add(profile);
            }
            profiles = List.copyOf(decoded);
            var manifests = new LinkedHashMap<UUID, DeploymentManifest>();
            for (Object value : list(root.get("deployments"), 64)) {
                var manifest = deployment(value);
                var profile = profiles.stream().filter(candidate -> candidate.id().equals(manifest.profileId()))
                        .findFirst().orElseThrow(TrustedYamlRegistry::invalid);
                if (!manifest.fingerprint().equals(profile.fingerprint())
                        || !manifest.endpointAlias().equals(profile.endpointAlias())
                        || !manifest.endpointFingerprint().equals(ModelDigests.sha256(endpoints.get(profile.endpointAlias()).toASCIIString()))
                        || !manifest.identity().equals(profile.identity())
                        || !manifest.capabilities().equals(profile.capabilities())
                        || manifests.putIfAbsent(profile.id(), manifest) != null) throw invalid();
            }
            deployments = Map.copyOf(manifests);
        } catch (IOException | RuntimeException error) {
            throw invalid();
        }
    }

    public Map<String, URI> endpoints() { return endpoints; }
    @Override public List<ModelProfile> profiles() { return profiles; }
    @Override public Optional<DeploymentManifest> find(UUID profileId) { return Optional.ofNullable(deployments.get(profileId)); }

    private static Map<String, URI> parseEndpoints(Object value, boolean allowHttpLoopback) {
        if (!(value instanceof Map<?, ?> input) || input.isEmpty() || input.size() > 64) throw invalid();
        var result = new LinkedHashMap<String, URI>();
        for (var entry : input.entrySet()) {
            String alias = text(entry.getKey());
            if (!alias.matches("[a-z][a-z0-9_-]{0,63}")) throw invalid();
            URI endpoint = URI.create(text(entry.getValue()));
            String host = endpoint.getHost();
            boolean loopback = "127.0.0.1".equals(host) || "[::1]".equals(host) || "::1".equals(host);
            boolean permittedScheme = "https".equals(endpoint.getScheme())
                    || (allowHttpLoopback && loopback && "http".equals(endpoint.getScheme()));
            if (!permittedScheme || host == null || endpoint.getUserInfo() != null || endpoint.getQuery() != null
                    || endpoint.getFragment() != null || endpoint.isOpaque()
                    || !(endpoint.getPath().isEmpty() || endpoint.getPath().equals("/"))
                    || endpoint.getPort() > 65535 || endpoint.getPort() == 0) throw invalid();
            result.put(alias, endpoint);
        }
        return Map.copyOf(result);
    }

    private static ModelProfile profile(Object value) {
        var input = object(value, Set.of("id", "key", "revision", "endpointAlias", "identity", "limits", "generation", "capabilities", "secretReference"));
        var limits = object(input.get("limits"), Set.of("contextTokens", "maxOutputTokens", "maxRequestBytes", "maxResponseBytes", "concurrency", "timeoutMillis"));
        var generation = object(input.get("generation"), Set.of("temperature", "topP", "seed", "stop"));
        return new ModelProfile(UUID.fromString(text(input.get("id"))), text(input.get("key")), integer(input.get("revision")),
                text(input.get("endpointAlias")), identity(input.get("identity")),
                new Limits(number(limits.get("contextTokens")), number(limits.get("maxOutputTokens")),
                        number(limits.get("maxRequestBytes")), number(limits.get("maxResponseBytes")),
                        number(limits.get("concurrency")), number(limits.get("timeoutMillis"))),
                new Generation(decimal(generation.get("temperature")), decimal(generation.get("topP")),
                        integer(generation.get("seed")), strings(generation.get("stop"), 16)),
                capabilities(input.get("capabilities")), text(input.get("secretReference")));
    }

    private static Identity identity(Object value) {
        var input = object(value, Set.of("servedModel", "ggufSha256", "quantization", "adapterSha256", "llamaBuild", "chatTemplateSha256", "toolAdapterVersion"));
        return new Identity(text(input.get("servedModel")), text(input.get("ggufSha256")), text(input.get("quantization")),
                strings(input.get("adapterSha256"), 8), text(input.get("llamaBuild")), text(input.get("chatTemplateSha256")),
                text(input.get("toolAdapterVersion")));
    }

    private static Capabilities capabilities(Object value) {
        var input = object(value, Set.of("toolCalling", "jsonObject"));
        return new Capabilities(bool(input.get("toolCalling")), bool(input.get("jsonObject")));
    }

    private static DeploymentManifest deployment(Object value) {
        var input = object(value, Set.of("profileId", "fingerprint", "endpointAlias", "endpointFingerprint", "identity", "capabilities", "approved", "evidenceReference"));
        return new DeploymentManifest(UUID.fromString(text(input.get("profileId"))), text(input.get("fingerprint")),
                text(input.get("endpointAlias")), text(input.get("endpointFingerprint")), identity(input.get("identity")),
                capabilities(input.get("capabilities")), bool(input.get("approved")), text(input.get("evidenceReference")));
    }

    private static Map<String, Object> object(Object value, Set<String> fields) {
        if (!(value instanceof Map<?, ?> input) || !input.keySet().equals(fields)) throw invalid();
        var result = new LinkedHashMap<String, Object>();
        input.forEach((key, item) -> result.put((String) key, item));
        return result;
    }
    private static List<?> list(Object value, int maximum) {
        if (!(value instanceof List<?> result) || result.size() > maximum) throw invalid();
        return result;
    }
    private static List<String> strings(Object value, int maximum) {
        return list(value, maximum).stream().map(TrustedYamlRegistry::text).toList();
    }
    private static String text(Object value) {
        if (!(value instanceof String result) || result.length() > 4096) throw invalid();
        return result;
    }
    private static long integer(Object value) {
        if (!(value instanceof Integer || value instanceof Long)) throw invalid();
        return ((Number) value).longValue();
    }
    private static int number(Object value) { return Math.toIntExact(integer(value)); }
    private static double decimal(Object value) {
        if (!(value instanceof Number number) || !Double.isFinite(number.doubleValue())) throw invalid();
        return number.doubleValue();
    }
    private static boolean bool(Object value) {
        if (!(value instanceof Boolean result)) throw invalid();
        return result;
    }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid trusted model registry"); }
}
