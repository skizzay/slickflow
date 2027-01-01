package ai.slickflow.agent.session.application;

import ai.slickflow.agent.session.application.port.in.ManageSessions;
import ai.slickflow.agent.session.application.port.out.AgentStore;
import ai.slickflow.agent.session.application.port.out.ModelPins;
import ai.slickflow.agent.session.application.port.out.RunCommands;
import ai.slickflow.agent.session.application.port.out.TransactionBoundary;
import ai.slickflow.agent.session.application.port.out.WorkspaceReadiness;
import ai.slickflow.agent.session.domain.AccessPolicy;
import ai.slickflow.agent.session.domain.HistoryGap;
import ai.slickflow.agent.session.domain.AgentState.Conflict;
import ai.slickflow.agent.session.domain.AgentState.Event;
import ai.slickflow.agent.session.domain.AgentState.Run;
import ai.slickflow.agent.session.domain.AgentState.RunStatus;
import ai.slickflow.agent.session.domain.RunControl.Accepted;
import ai.slickflow.agent.session.domain.RunControl.Action;
import ai.slickflow.agent.session.domain.RunControl.Command;
import ai.slickflow.agent.session.domain.RunControl.Request;
import ai.slickflow.agent.session.domain.AgentState.Session;
import ai.slickflow.agent.session.domain.AgentState.StartRun;
import ai.slickflow.agent.session.domain.AgentState.Unavailable;
import ai.slickflow.agent.session.domain.ApiDigests;
import ai.slickflow.agent.session.domain.ApiFailure;
import ai.slickflow.agent.session.domain.ApiFailure.Code;
import ai.slickflow.agent.session.domain.ApiState.Caller;
import ai.slickflow.agent.session.domain.ApiState.Created;
import ai.slickflow.agent.session.domain.ApiState.Grant;
import ai.slickflow.agent.session.domain.ApiState.HistoryPage;
import ai.slickflow.agent.session.domain.ApiState.Permission;
import ai.slickflow.agent.session.domain.ApiState.PublicProfile;
import ai.slickflow.agent.session.domain.ApiState.SessionView;
import ai.slickflow.agent.session.domain.ApiState.Submitted;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;

/** Authenticated commands; model resolution never executes inference or runs inside a session lock. */
@RequiredArgsConstructor
public final class SessionManagementService implements ManageSessions {
    private final AgentStore store;
    private final TransactionBoundary transactions;
    private final ModelPins models;
    private final AccessPolicy policy;
    private final Supplier<UUID> ids;
    private final RunCommands commands;
    private final WorkspaceReadiness workspaces;

    @Override public Created create(Caller caller, UUID projectId, String title, UUID key) {
        Grant grant = policy.authorize(caller, Permission.SESSION_WRITE);
        policy.profiles(grant, projectId, false);
        required(key);
        if (title == null || title.isBlank() || title.length() > 512 || title.chars().anyMatch(Character::isISOControl))
            throw new ApiFailure(Code.INVALID_REQUEST);
        Session candidate;
        try { candidate = new Session(ids.get(), projectId, caller.issuer(), caller.subject(), title, "OPEN", 0, 1); }
        catch (IllegalArgumentException failure) { throw new ApiFailure(Code.INVALID_REQUEST, failure); }
        String digest = ApiDigests.create(projectId, title);
        return execute(() -> store.createWithReceipt(candidate, key, digest));
    }

    @Override public SessionView session(Caller caller, UUID sessionId) {
        Grant grant = policy.authorize(caller, Permission.SESSION_READ);
        required(sessionId);
        return execute(() -> {
            SessionView view;
            try { view = store.view(sessionId); }
            catch (Conflict failure) { throw new ApiFailure(Code.NOT_FOUND, failure); }
            policy.requireOwned(caller, grant, view.session());
            return view;
        });
    }

    @Override public HistoryPage history(Caller caller, UUID sessionId, long after, int limit) {
        Grant grant = policy.authorize(caller, Permission.SESSION_READ);
        required(sessionId);
        if (after < 0 || limit < 1 || limit > 100) throw new ApiFailure(Code.INVALID_REQUEST);
        return execute(() -> {
            var session = owned(caller, grant, sessionId);
            if (after >= session.nextEventSequence()) throw new ApiFailure(Code.INVALID_REQUEST);
            var rows = store.events(sessionId, after, limit + 1);
            if (rows.isEmpty() && after < session.nextEventSequence() - 1)
                throw new HistoryGap(session.nextEventSequence() - 1);
            var events = new ArrayList<Event>();
            long cursor = after;
            for (Event row : rows) {
                if (events.size() == limit) break;
                if (row.sequence() != cursor + 1) {
                    if (events.isEmpty()) throw new HistoryGap(row.sequence() - 1);
                    break;
                }
                events.add(publicEvent(row));
                cursor = row.sequence();
            }
            return new HistoryPage(events, cursor, rows.size() > events.size() || cursor < session.nextEventSequence() - 1);
        });
    }

    private static Event publicEvent(Event event) {
        return switch (event.type()) {
            case "USER_INPUT" -> event;
            case "ASSISTANT_OUTPUT" -> new Event(event.sequence(), event.runId(), event.type(),
                    Map.of("content", event.payload().getOrDefault("content", "")));
            case "RUN_PAUSED", "RUN_RESUMED", "RUN_PAUSE_REQUESTED", "RUN_CANCEL_REQUESTED",
                 "RUN_CANCELLED", "RUN_FAILED", "RUN_RECONCILING" ->
                    new Event(event.sequence(), event.runId(), event.type(), Map.of());
            default -> new Event(event.sequence(), event.runId(), "REDACTED", Map.of());
        };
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

    @Override public Accepted control(Caller caller, Request request) {
        Grant grant = policy.authorize(caller, Permission.SESSION_WRITE);
        required(request);
        var target = execute(() -> {
            var run = store.findRun(request.runId()).orElseThrow(() -> new ApiFailure(Code.NOT_FOUND));
            return new ControlTarget(run, owned(caller, grant, run.sessionId()));
        });
        var command = new Command(request, target.session().id(), target.session().projectId(),
                caller.issuer(), caller.subject(), ApiDigests.control(request));
        var replay = execute(() -> commands.replayControl(command));
        if (replay.isPresent()) return replay.get();
        if (request.action() == Action.RESUME) {
            authorizeResume(grant, target, request);
            workspaces.verify(request.runId());
        }
        return execute(() -> commands.control(command));
    }

    private void authorizeResume(Grant grant, ControlTarget target, Request request) {
        var run = target.run();
        if (run.status() != RunStatus.PAUSED || run.version() != request.version()) throw new ApiFailure(Code.CONFLICT);
        UUID profileId = request.profileId() == null ? run.profileRevisionId() : request.profileId();
        if (!policy.profiles(grant, target.session().projectId(), true).contains(profileId))
            throw new ApiFailure(Code.FORBIDDEN);
        if (!models.resolve(profileId).id().equals(profileId)) throw new ApiFailure(Code.MODEL_UNAVAILABLE);
    }

    private record ControlTarget(Run run, Session session) {}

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
        catch (Conflict failure) { throw new ApiFailure(Code.NOT_FOUND, failure); }
        policy.requireOwned(caller, grant, session);
        return session;
    }
    private <T> T execute(Supplier<T> operation) {
        try { return transactions.required(operation); }
        catch (Conflict failure) { throw new ApiFailure(Code.CONFLICT, failure); }
        catch (Unavailable failure) { throw new ApiFailure(Code.STORAGE_UNAVAILABLE, failure); }
        catch (IllegalArgumentException failure) { throw new ApiFailure(Code.INVALID_REQUEST, failure); }
    }
    private static void required(Object value) { if (value == null) throw new ApiFailure(Code.INVALID_REQUEST); }
}
