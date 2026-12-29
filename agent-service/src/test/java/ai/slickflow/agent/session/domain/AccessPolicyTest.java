package ai.slickflow.agent.session.domain;

import ai.slickflow.agent.session.domain.AgentState.Session;
import ai.slickflow.agent.session.domain.ApiFailure.Code;
import ai.slickflow.agent.session.domain.ApiState.Caller;
import ai.slickflow.agent.session.domain.ApiState.Grant;
import ai.slickflow.agent.session.domain.ApiState.Kind;
import ai.slickflow.agent.session.domain.ApiState.Permission;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

class AccessPolicyTest {
    private static final String ISSUER = "https://issuer.example";
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID PROFILE = UUID.randomUUID();

    @Test
    void scopesTrustedGrantsAndIssuerAreAllRequiredAndWorkersAreAlwaysDenied() {
        // Arrange
        var full = new Grant("principal", Kind.USER, Set.of(Permission.SESSION_READ), Map.of(PROJECT, Set.of(PROFILE)));
        var noPermission = new Grant("principal", Kind.USER, Set.of(), Map.of(PROJECT, Set.of(PROFILE)));
        var worker = new Grant("principal", Kind.WORKER, Set.of(Permission.SESSION_READ), Map.of(PROJECT, Set.of(PROFILE)));
        var permitted = new Caller(ISSUER, "principal", Set.of(Permission.SESSION_READ.scope()));
        var missingScope = new Caller(ISSUER, "principal", Set.of());
        var wrongIssuer = new Caller("https://other.example", "principal", permitted.scopes());
        var unknownSubject = new Caller(ISSUER, "other", permitted.scopes());
        var policy = new AccessPolicy(ISSUER, List.of(full));
        // Act
        Grant authorized = policy.authorize(permitted, Permission.SESSION_READ);
        var failures = List.of(
                catchThrowable(() -> policy.authorize(missingScope, Permission.SESSION_READ)),
                catchThrowable(() -> policy.authorize(wrongIssuer, Permission.SESSION_READ)),
                catchThrowable(() -> policy.authorize(unknownSubject, Permission.SESSION_READ)),
                catchThrowable(() -> new AccessPolicy(ISSUER, List.of()).authorize(permitted, Permission.SESSION_READ)),
                catchThrowable(() -> new AccessPolicy(ISSUER, List.of(noPermission)).authorize(permitted, Permission.SESSION_READ)),
                catchThrowable(() -> new AccessPolicy(ISSUER, List.of(worker)).authorize(permitted, Permission.SESSION_READ)));
        // Assert
        assertThat(authorized).isEqualTo(full);
        assertThat(failures).allSatisfy(failure -> {
            assertThat(failure).isInstanceOf(ApiFailure.class);
            assertThat(((ApiFailure) failure).code()).isEqualTo(Code.FORBIDDEN);
        });
    }

    @Test
    void initialPolicyAllowsOnlyOneHumanAndExplicitServiceGrants() {
        // Arrange
        var first = new Grant("human", Kind.USER, Set.of(Permission.SESSION_WRITE), Map.of(PROJECT, Set.of()));
        var second = new Grant("other-human", Kind.USER, Set.of(Permission.SESSION_WRITE), Map.of(PROJECT, Set.of()));
        var service = new Grant("service", Kind.SERVICE, Set.of(Permission.SESSION_WRITE), Map.of(PROJECT, Set.of()));
        var caller = new Caller(ISSUER, "service", Set.of(Permission.SESSION_WRITE.scope()));
        // Act
        Throwable multipleUsers = catchThrowable(() -> new AccessPolicy(ISSUER, List.of(first, second)));
        Throwable duplicateSubject = catchThrowable(() -> new AccessPolicy(ISSUER, List.of(first, first)));
        var policy = new AccessPolicy(ISSUER, List.of(first, service));
        Grant authorizedService = policy.authorize(caller, Permission.SESSION_WRITE);
        // Assert
        assertThat(multipleUsers).isInstanceOf(IllegalArgumentException.class);
        assertThat(duplicateSubject).isInstanceOf(IllegalArgumentException.class);
        assertThat(authorizedService.kind()).isEqualTo(Kind.SERVICE);
    }

    @Test
    void projectAndOwnerChecksConcealForeignResources() {
        // Arrange
        var grant = new Grant("principal", Kind.USER, Set.of(Permission.SESSION_READ), Map.of(PROJECT, Set.of(PROFILE)));
        var caller = new Caller(ISSUER, "principal", Set.of(Permission.SESSION_READ.scope()));
        var policy = new AccessPolicy(ISSUER, List.of(grant));
        var foreignOwner = new Session(UUID.randomUUID(), PROJECT, ISSUER, "other", "fixture", "OPEN", 0, 1);
        var foreignProject = new Session(UUID.randomUUID(), UUID.randomUUID(), ISSUER, "principal", "fixture", "OPEN", 0, 1);
        // Act
        Throwable readProject = catchThrowable(() -> policy.profiles(grant, foreignProject.projectId(), true));
        Throwable createProject = catchThrowable(() -> policy.profiles(grant, foreignProject.projectId(), false));
        Throwable readOwner = catchThrowable(() -> policy.requireOwned(caller, grant, foreignOwner));
        Throwable readForeignProject = catchThrowable(() -> policy.requireOwned(caller, grant, foreignProject));
        // Assert
        assertThat(((ApiFailure) readProject).code()).isEqualTo(Code.NOT_FOUND);
        assertThat(((ApiFailure) createProject).code()).isEqualTo(Code.FORBIDDEN);
        assertThat(((ApiFailure) readOwner).code()).isEqualTo(Code.NOT_FOUND);
        assertThat(((ApiFailure) readForeignProject).code()).isEqualTo(Code.NOT_FOUND);
    }

    @Test
    void trustedGrantDefensivelyCopiesProjectAndPermissionCollections() {
        // Arrange
        var permissions = new HashSet<>(Set.of(Permission.SESSION_READ));
        var profileIds = new HashSet<>(Set.of(PROFILE));
        var projects = new HashMap<UUID, Set<UUID>>();
        projects.put(PROJECT, profileIds);
        // Act
        var grant = new Grant("principal", Kind.USER, permissions, projects);
        permissions.clear(); profileIds.clear(); projects.clear();
        Throwable exposedMutation = catchThrowable(() -> grant.projects().get(PROJECT).clear());
        // Assert
        assertThat(grant.permissions()).containsExactly(Permission.SESSION_READ);
        assertThat(grant.projects()).containsEntry(PROJECT, Set.of(PROFILE));
        assertThat(exposedMutation).isInstanceOf(UnsupportedOperationException.class);
    }
}
