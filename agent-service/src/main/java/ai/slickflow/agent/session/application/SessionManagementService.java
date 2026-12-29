package ai.slickflow.agent.session.application;

import ai.slickflow.agent.session.application.port.in.ManageSessions;
import ai.slickflow.agent.session.application.port.out.AgentStore;
import ai.slickflow.agent.session.application.port.out.ModelPins;
import ai.slickflow.agent.session.application.port.out.TransactionBoundary;
import ai.slickflow.agent.session.domain.AccessPolicy;
import ai.slickflow.agent.session.domain.AgentState.Conflict;
import ai.slickflow.agent.session.domain.AgentState.Run;
import ai.slickflow.agent.session.domain.AgentState.Session;
import ai.slickflow.agent.session.domain.AgentState.StartRun;
import ai.slickflow.agent.session.domain.AgentState.Unavailable;
import ai.slickflow.agent.session.domain.ApiDigests;
import ai.slickflow.agent.session.domain.ApiFailure;
import ai.slickflow.agent.session.domain.ApiFailure.Code;
import ai.slickflow.agent.session.domain.ApiState.Caller;
import ai.slickflow.agent.session.domain.ApiState.Created;
import ai.slickflow.agent.session.domain.ApiState.Grant;
import ai.slickflow.agent.session.domain.ApiState.Permission;
import ai.slickflow.agent.session.domain.ApiState.PublicProfile;
import ai.slickflow.agent.session.domain.ApiState.SessionView;
import ai.slickflow.agent.session.domain.ApiState.Submitted;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/** Authenticated commands; model resolution never executes inference or runs inside a session lock. */
public final class SessionManagementService implements ManageSessions {
    private final AgentStore store;
    private final TransactionBoundary transactions;
    private final ModelPins models;
    private final AccessPolicy policy;
    private final Supplier<UUID> ids;

    public SessionManagementService(AgentStore store, TransactionBoundary transactions, ModelPins models,
            AccessPolicy policy, Supplier<UUID> ids) {
        this.store = store; this.transactions = transactions; this.models = models; this.policy = policy; this.ids = ids;
    }

    @Override public Created create(Caller caller, UUID projectId, String title, UUID key) {
        Grant grant = policy.authorize(caller, Permission.SESSION_WRITE);
        policy.profiles(grant, projectId, false);
        required(key);
        if (title == null || title.isBlank() || title.length() > 512 || title.chars().anyMatch(Character::isISOControl))
            throw new ApiFailure(Code.INVALID_REQUEST);
        Session candidate;
        try { candidate = new Session(ids.get(), projectId, caller.issuer(), caller.subject(), title, "OPEN", 0, 1); }
        catch (IllegalArgumentException failure) { throw new ApiFailure(Code.INVALID_REQUEST); }
        String digest = ApiDigests.create(projectId, title);
        return execute(() -> store.createWithReceipt(candidate, key, digest));
    }

    @Override public SessionView session(Caller caller, UUID sessionId) {
        Grant grant = policy.authorize(caller, Permission.SESSION_READ);
        required(sessionId);
        return execute(() -> {
            SessionView view;
            try { view = store.view(sessionId); }
            catch (Conflict failure) { throw new ApiFailure(Code.NOT_FOUND); }
            policy.requireOwned(caller, grant, view.session());
            return view;
        });
    }

    @Override public Submitted submit(Caller caller, UUID sessionId, UUID profileId, Map<String, String> input,
            UUID key, long expectedSessionVersion) {
        Grant grant = policy.authorize(caller, Permission.SESSION_WRITE);
        required(sessionId); required(profileId); required(key);
        if (expectedSessionVersion < 0) throw new ApiFailure(Code.INVALID_REQUEST);
        Session session = execute(() -> owned(caller, grant, sessionId));
        if (!policy.profiles(grant, session.projectId(), true).contains(profileId)) throw new ApiFailure(Code.FORBIDDEN);
        Map<String, String> snapshot = ApiDigests.input(input);
        var command = new StartRun(sessionId, ids.get(), profileId, session.projectId(), caller.issuer(), caller.subject(), key,
                ApiDigests.submit(sessionId, profileId, snapshot, expectedSessionVersion), snapshot);
        var replay = execute(() -> store.replay(command));
        if (replay.isPresent()) return new Submitted(replay.get().runId(), sessionId, replay.get().inputEventSequence(), 0);
        PublicProfile profile = models.resolve(profileId);
        if (!profile.id().equals(profileId)) throw new ApiFailure(Code.MODEL_UNAVAILABLE);
        var submitted = execute(() -> store.submit(command, expectedSessionVersion));
        return new Submitted(submitted.runId(), sessionId, submitted.inputEventSequence(), 0);
    }

    @Override public Run run(Caller caller, UUID runId) {
        Grant grant = policy.authorize(caller, Permission.SESSION_READ);
        required(runId);
        return execute(() -> {
            Run run = store.findRun(runId).orElseThrow(() -> new ApiFailure(Code.NOT_FOUND));
            owned(caller, grant, run.sessionId());
            return run;
        });
    }

    @Override public List<PublicProfile> profiles(Caller caller, UUID projectId) {
        Grant grant = policy.authorize(caller, Permission.PROFILE_READ);
        var allowed = policy.profiles(grant, projectId, false);
        var visible = new ArrayList<PublicProfile>();
        for (UUID profileId : allowed.stream().sorted().toList()) {
            models.visible(profileId).ifPresent(profile -> {
                if (!profile.id().equals(profileId)) throw new ApiFailure(Code.MODEL_UNAVAILABLE);
                visible.add(profile);
            });
        }
        return List.copyOf(visible);
    }

    private Session owned(Caller caller, Grant grant, UUID sessionId) {
        Session session;
        try { session = store.session(sessionId); }
        catch (Conflict failure) { throw new ApiFailure(Code.NOT_FOUND); }
        policy.requireOwned(caller, grant, session);
        return session;
    }
    private <T> T execute(Supplier<T> operation) {
        try { return transactions.required(operation); }
        catch (Conflict failure) { throw new ApiFailure(Code.CONFLICT); }
        catch (Unavailable failure) { throw new ApiFailure(Code.STORAGE_UNAVAILABLE); }
        catch (IllegalArgumentException failure) { throw new ApiFailure(Code.INVALID_REQUEST); }
    }
    private static void required(Object value) { if (value == null) throw new ApiFailure(Code.INVALID_REQUEST); }
}
