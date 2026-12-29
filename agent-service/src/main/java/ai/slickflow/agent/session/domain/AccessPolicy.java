package ai.slickflow.agent.session.domain;

import ai.slickflow.agent.session.domain.AgentState.Session;
import ai.slickflow.agent.session.domain.ApiFailure.Code;
import ai.slickflow.agent.session.domain.ApiState.Caller;
import ai.slickflow.agent.session.domain.ApiState.Grant;
import ai.slickflow.agent.session.domain.ApiState.Kind;
import ai.slickflow.agent.session.domain.ApiState.Permission;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Trusted grants intersect with verified token scopes; neither input grants authority alone. */
public final class AccessPolicy {
    private final String issuer;
    private final Map<String, Grant> grants;

    public AccessPolicy(String issuer, List<Grant> grants) {
        ApiState.text(issuer, 1024);
        if (grants == null || grants.size() > 64) throw new IllegalArgumentException("Invalid agent access policy");
        var copy = new HashMap<String, Grant>();
        int users = 0;
        for (Grant grant : grants) {
            if (grant == null || copy.putIfAbsent(grant.subject(), grant) != null)
                throw new IllegalArgumentException("Invalid agent access policy");
            if (grant.kind() == Kind.USER) users++;
        }
        if (users > 1) throw new IllegalArgumentException("Initial agent access permits at most one human user");
        this.issuer = issuer;
        this.grants = Map.copyOf(copy);
    }

    public Grant authorize(Caller caller, Permission permission) {
        if (caller == null || !issuer.equals(caller.issuer())) throw new ApiFailure(Code.FORBIDDEN);
        Grant grant = grants.get(caller.subject());
        if (grant == null || grant.kind() == Kind.WORKER || !grant.permissions().contains(permission)
                || !caller.scopes().contains(permission.scope())) throw new ApiFailure(Code.FORBIDDEN);
        return grant;
    }

    public Set<UUID> profiles(Grant grant, UUID projectId, boolean conceal) {
        if (projectId == null) throw new ApiFailure(Code.INVALID_REQUEST);
        var profiles = grant.projects().get(projectId);
        if (profiles == null) throw new ApiFailure(conceal ? Code.NOT_FOUND : Code.FORBIDDEN);
        return profiles;
    }

    public void requireOwned(Caller caller, Grant grant, Session session) {
        if (session == null || !grant.projects().containsKey(session.projectId())
                || !caller.issuer().equals(session.ownerIssuer()) || !caller.subject().equals(session.ownerSubject())) {
            throw new ApiFailure(Code.NOT_FOUND);
        }
    }
}
