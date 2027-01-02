package ai.slickflow.agent.config;

import ai.slickflow.agent.session.domain.AccessPolicy;
import ai.slickflow.agent.session.domain.ApiState.Grant;
import ai.slickflow.agent.session.domain.ApiState.Kind;
import ai.slickflow.agent.session.domain.ApiState.Permission;
import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "slickflow.agent.api", ignoreUnknownFields = false)
public record AgentApiSettings(@DefaultValue("false") boolean enabled, String issuer, String audience, String jwkSetUri,
        @DefaultValue("false") boolean allowHttpLoopbackJwks, @DefaultValue("65536") int maxBodyBytes, List<Binding> grants) {
    public AgentApiSettings {
        if (!enabled || issuer == null || audience == null || audience.isBlank() || audience.length() > 128
                || maxBodyBytes < 1024 || maxBodyBytes > 65536 || grants == null || grants.isEmpty() || grants.size() > 64)
            throw invalid();
        validateUri(issuer, false);
        validateUri(jwkSetUri, allowHttpLoopbackJwks);
        grants = List.copyOf(grants);
    }
    public AccessPolicy policy() { return new AccessPolicy(issuer, grants.stream().map(Binding::grant).toList()); }
    public record Binding(String subject, Kind kind, Set<Permission> permissions, List<Project> projects) {
        Grant grant() {
            if (projects == null || projects.isEmpty() || projects.size() > 64) throw invalid();
            var allowed = new HashMap<UUID, Set<UUID>>();
            for (Project project : projects) {
                if (project == null || project.id() == null || project.profiles() == null
                        || allowed.putIfAbsent(project.id(), Set.copyOf(project.profiles())) != null) throw invalid();
            }
            return new Grant(subject, kind, permissions, allowed);
        }
    }
    public record Project(UUID id, Set<UUID> profiles) { }
    private static void validateUri(String value, boolean localHttp) {
        try {
            var uri = URI.create(value);
            var host = uri.getHost();
            boolean loopback = "127.0.0.1".equals(host) || "[::1]".equals(host);
            if (host == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                    || !("https".equals(uri.getScheme()) || (localHttp && loopback && "http".equals(uri.getScheme())))
                    || uri.getPort() == 0 || uri.getPort() > 65535) throw invalid();
        } catch (RuntimeException failure) { throw invalid(); }
    }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Complete trusted agent API settings are required"); }
}
