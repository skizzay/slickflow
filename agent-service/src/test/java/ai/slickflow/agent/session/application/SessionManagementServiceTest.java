package ai.slickflow.agent.session.application;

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
import ai.slickflow.agent.session.domain.RunControl.Request;
import ai.slickflow.agent.session.domain.AgentState.Session;
import ai.slickflow.agent.session.domain.AgentState.StartRun;
import ai.slickflow.agent.session.domain.AgentState.Submission;
import ai.slickflow.agent.session.domain.AgentState.Unavailable;
import ai.slickflow.agent.session.domain.ApiDigests;
import ai.slickflow.agent.session.domain.ApiFailure;
import ai.slickflow.agent.session.domain.ApiFailure.Code;
import ai.slickflow.agent.session.domain.ApiState.Caller;
import ai.slickflow.agent.session.domain.ApiState.Created;
import ai.slickflow.agent.session.domain.ApiState.Grant;
import ai.slickflow.agent.session.domain.ApiState.Kind;
import ai.slickflow.agent.session.domain.ApiState.Permission;
import ai.slickflow.agent.session.domain.ApiState.PublicProfile;
import ai.slickflow.agent.session.domain.ApiState.SessionView;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SessionManagementServiceTest {
    private static final String ISSUER = "https://issuer.example";
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID SESSION = UUID.randomUUID();
    private static final UUID PROFILE = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID OTHER_PROFILE = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final Caller CALLER = new Caller(ISSUER, "human", Set.of("agent.sessions.read", "agent.sessions.write", "agent.models.read"));
    @Mock AgentStore store;
    @Mock ModelPins models;
    @Mock RunCommands commands;
    @Mock Supplier<UUID> ids;
    @Mock WorkspaceReadiness workspaces;
    @Spy InlineTransactions transactions = new InlineTransactions();
    @Spy AccessPolicy policy = new AccessPolicy(ISSUER, List.of(new Grant("human", Kind.USER,
            Set.of(Permission.SESSION_READ, Permission.SESSION_WRITE, Permission.PROFILE_READ), Map.of(PROJECT, Set.of(PROFILE, OTHER_PROFILE)))));
    @InjectMocks SessionManagementService service;
    @Captor ArgumentCaptor<Session> candidate;
    @Captor ArgumentCaptor<StartRun> command;

    @Test
    void createsUsingVerifiedCallerOwnershipAndServerComputedDigest() {
        // Arrange
        UUID id = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        when(ids.get()).thenReturn(id);
        when(store.createWithReceipt(any(), eq(key), any())).thenReturn(new Created(id, 0));
        // Act
        Created created = service.create(CALLER, PROJECT, "fixture", key);
        // Assert
        assertThat(created).isEqualTo(new Created(id, 0));
        verify(store).createWithReceipt(candidate.capture(), eq(key), eq(ApiDigests.create(PROJECT, "fixture")));
        assertThat(candidate.getValue().ownerIssuer()).isEqualTo(CALLER.issuer());
        assertThat(candidate.getValue().ownerSubject()).isEqualTo(CALLER.subject());
        assertThat(candidate.getValue().projectId()).isEqualTo(PROJECT);
        verifyNoInteractions(models);
    }

    @Test
    void rejectsMissingWriteScopeBeforeAnyStorageOrModelInteraction() {
        // Arrange
        var readOnly = new Caller(ISSUER, "human", Set.of(Permission.SESSION_READ.scope()));
        // Act
        Throwable failure = catchThrowable(() -> service.create(readOnly, PROJECT, "fixture", UUID.randomUUID()));
        // Assert
        assertThat(failure).isInstanceOf(ApiFailure.class);
        assertThat(((ApiFailure) failure).code()).isEqualTo(Code.FORBIDDEN);
        verifyNoInteractions(store, models, ids);
    }

    @Test
    void readsTheOwnedSessionAndCurrentRunFromOneStoreSnapshot() {
        // Arrange
        var expected = new SessionView(session(0, "human"), UUID.randomUUID());
        when(store.view(SESSION)).thenReturn(expected);
        // Act
        var actual = service.session(CALLER, SESSION);
        // Assert
        assertThat(actual).isEqualTo(expected);
        verify(store).view(SESSION);
        verify(store, never()).session(any());
        verify(store, never()).currentRun(any());
        verifyNoInteractions(models, ids);
    }

    @Test
    void concealsForeignOwnershipAndMissingSessions() {
        // Arrange
        UUID missing = UUID.randomUUID();
        when(store.view(SESSION)).thenReturn(new SessionView(session(0, "other"), null));
        when(store.view(missing)).thenThrow(new Conflict());
        // Act
        Throwable foreign = catchThrowable(() -> service.session(CALLER, SESSION));
        Throwable absent = catchThrowable(() -> service.session(CALLER, missing));
        // Assert
        assertThat(((ApiFailure) foreign).code()).isEqualTo(Code.NOT_FOUND);
        assertThat(((ApiFailure) absent).code()).isEqualTo(Code.NOT_FOUND);
        verifyNoInteractions(models, ids);
    }

    @Test
    void exactReplayReturnsOriginalReceiptEvenWhenSessionAdvancedAndModelsAreUnavailable() {
        // Arrange
        UUID key = UUID.randomUUID();
        UUID original = UUID.randomUUID();
        when(store.session(SESSION)).thenReturn(session(99, "human"));
        when(ids.get()).thenReturn(UUID.randomUUID());
        when(store.replay(any())).thenReturn(Optional.of(new Submission(original, 3, true)));
        // Act
        var submitted = service.submit(CALLER, SESSION, PROFILE, Map.of("text", "fixture"), key, 0);
        // Assert
        assertThat(submitted.runId()).isEqualTo(original);
        assertThat(submitted.sessionId()).isEqualTo(SESSION);
        assertThat(submitted.inputEventSequence()).isEqualTo(3);
        assertThat(submitted.version()).isZero();
        verify(store).replay(command.capture());
        assertThat(command.getValue().requestDigest()).isEqualTo(ApiDigests.submit(SESSION, PROFILE, Map.of("text", "fixture"), 0));
        assertThat(command.getValue().profileRevisionId()).isEqualTo(PROFILE);
        verify(store, never()).submit(any(), eq(0L));
        verifyNoInteractions(models);
    }

    @Test
    void newSubmissionResolvesOnlyTheAllowedModelOutsideSessionTransactions() {
        // Arrange
        UUID runId = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        var resolvedInsideTransaction = new AtomicBoolean(true);
        when(store.session(SESSION)).thenReturn(session(0, "human"));
        when(ids.get()).thenReturn(runId);
        when(store.replay(any())).thenReturn(Optional.empty());
        when(models.resolve(PROFILE)).thenAnswer(invocation -> {
            resolvedInsideTransaction.set(transactions.active);
            return new PublicProfile(PROFILE, "fixture", 1, false, true);
        });
        when(store.submit(any(), eq(0L))).thenReturn(new Submission(runId, 1, false));
        // Act
        var submitted = service.submit(CALLER, SESSION, PROFILE, Map.of("text", "fixture"), key, 0);
        // Assert
        assertThat(submitted.runId()).isEqualTo(runId);
        assertThat(submitted.version()).isZero();
        assertThat(resolvedInsideTransaction).isFalse();
        var ordered = inOrder(store, models);
        ordered.verify(store).session(SESSION);
        ordered.verify(store).replay(any());
        ordered.verify(models).resolve(PROFILE);
        ordered.verify(store).submit(any(), eq(0L));
    }

    @Test
    void unlistedProfileIsDeniedBeforeReplayOrModelSelection() {
        // Arrange
        when(store.session(SESSION)).thenReturn(session(0, "human"));
        // Act
        Throwable failure = catchThrowable(() -> service.submit(CALLER, SESSION, UUID.randomUUID(), Map.of(), UUID.randomUUID(), 0));
        // Assert
        assertThat(((ApiFailure) failure).code()).isEqualTo(Code.FORBIDDEN);
        verify(store, never()).replay(any());
        verifyNoInteractions(models, ids);
    }

    @Test
    void profileListingUsesOnlyTheGrantedIdsAndReturnsSafeQualifiedMetadata() {
        // Arrange
        var available = new PublicProfile(OTHER_PROFILE, "available", 2, false, true);
        when(models.visible(PROFILE)).thenReturn(Optional.empty());
        when(models.visible(OTHER_PROFILE)).thenReturn(Optional.of(available));
        // Act
        var profiles = service.profiles(CALLER, PROJECT);
        // Assert
        assertThat(profiles).containsExactly(available);
        verify(models).visible(PROFILE);
        verify(models).visible(OTHER_PROFILE);
        verifyNoInteractions(store, ids);
    }

    @Test
    void readFailuresDistinguishStorageUnavailabilityFromHiddenMissingRuns() {
        // Arrange
        UUID runId = UUID.randomUUID();
        var root = new IllegalStateException("synthetic storage failure");
        var unavailable = new Unavailable(root);
        when(store.view(SESSION)).thenThrow(unavailable);
        when(store.findRun(runId)).thenReturn(Optional.empty());
        // Act
        Throwable storage = catchThrowable(() -> service.session(CALLER, SESSION));
        Throwable missing = catchThrowable(() -> service.run(CALLER, runId));
        // Assert
        assertThat(((ApiFailure) storage).code()).isEqualTo(Code.STORAGE_UNAVAILABLE);
        assertThat(((ApiFailure) missing).code()).isEqualTo(Code.NOT_FOUND);
        assertThat(storage).hasCause(unavailable).hasRootCause(root);
        verifyNoInteractions(models, ids);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void resumeVerifiesTheReplacementPinOutsideTransactionsBeforeWriting(boolean matching) {
        // Arrange
        var runId = UUID.randomUUID();
        var request = new Request(runId, Action.RESUME, OTHER_PROFILE, UUID.randomUUID(), 3);
        var resolvedInsideTransaction = new AtomicBoolean(true);
        when(store.findRun(runId)).thenReturn(Optional.of(new Run(runId, SESSION, PROFILE, 1, 2,
                RunStatus.PAUSED, "AWAIT_RESUME", 3)));
        when(store.session(SESSION)).thenReturn(session(4, "human"));
        when(commands.replayControl(any())).thenReturn(Optional.empty());
        when(models.resolve(OTHER_PROFILE)).thenAnswer(invocation -> {
            resolvedInsideTransaction.set(transactions.active);
            return new PublicProfile(matching ? OTHER_PROFILE : PROFILE, "fixture", 1, false, true);
        });
        if (matching) when(commands.control(any())).thenReturn(new Accepted(runId, RunStatus.QUEUED, 4));

        // Act
        var result = matching ? service.control(CALLER, request) : null;
        var failure = matching ? null : catchThrowable(() -> service.control(CALLER, request));

        // Assert
        assertThat(resolvedInsideTransaction).isFalse();
        if (matching) {
            assertThat(result).isEqualTo(new Accepted(runId, RunStatus.QUEUED, 4));
            var ordered = inOrder(commands, models);
            ordered.verify(commands).replayControl(any());
            ordered.verify(models).resolve(OTHER_PROFILE);
            ordered.verify(commands).control(any());
        } else {
            assertThat(failure).isInstanceOfSatisfying(ApiFailure.class,
                    rejected -> assertThat(rejected.code()).isEqualTo(Code.MODEL_UNAVAILABLE));
            verify(commands, never()).control(any());
        }
    }

    @Test
    void ownedHistoryReturnsCommittedSequenceAndRedactsInternalPayloads() {
        // Arrange
        var run = UUID.randomUUID();
        var owner = new Session(SESSION, PROJECT, ISSUER, "human", "fixture", "OPEN", 4, 6);
        when(store.session(SESSION)).thenReturn(owner);
        when(store.events(SESSION, 0, 5)).thenReturn(List.of(
                new Event(1, run, "USER_INPUT", Map.of("message", "fixture prompt")),
                new Event(2, run, "ASSISTANT_OUTPUT", Map.of("content", "answer", "internal", "fixture hidden")),
                new Event(3, run, "INTERNAL_CHECKPOINT", Map.of("raw", "fixture hidden")),
                new Event(4, run, "RUN_PAUSED", Map.of("reason", "fixture hidden")),
                new Event(5, run, "RUN_RESUMED", Map.of())));

        // Act
        var page = service.history(CALLER, SESSION, 0, 4);

        // Assert
        assertThat(page.nextAfter()).isEqualTo(4);
        assertThat(page.hasMore()).isTrue();
        assertThat(page.events()).containsExactly(
                new Event(1, run, "USER_INPUT", Map.of("message", "fixture prompt")),
                new Event(2, run, "ASSISTANT_OUTPUT", Map.of("content", "answer")),
                new Event(3, run, "REDACTED", Map.of()), new Event(4, run, "RUN_PAUSED", Map.of()));
    }

    @Test
    void historyRejectsForeignOwnershipBeforeReadingEvents() {
        // Arrange
        when(store.session(SESSION)).thenReturn(session(0, "different-owner"));

        // Act
        var failure = catchThrowable(() -> service.history(CALLER, SESSION, 0, 10));

        // Assert
        assertThat(failure).isInstanceOfSatisfying(ApiFailure.class,
                rejected -> assertThat(rejected.code()).isEqualTo(Code.NOT_FOUND));
        verify(store, never()).events(any(), eq(0L), eq(11));
    }

    @Test
    void historyRejectsCursorsAheadOfTheSessionAndKeepsAnEmptyCursorStable() {
        // Arrange
        when(store.session(SESSION)).thenReturn(new Session(SESSION, PROJECT, ISSUER, "human",
                "fixture", "OPEN", 1, 2));
        when(store.events(SESSION, 1, 11)).thenReturn(List.of());

        // Act
        var empty = service.history(CALLER, SESSION, 1, 10);
        var ahead = catchThrowable(() -> service.history(CALLER, SESSION, 2, 10));
        var tooLarge = catchThrowable(() -> service.history(CALLER, SESSION, 0, 101));

        // Assert
        assertThat(empty.nextAfter()).isEqualTo(1);
        assertThat(empty.hasMore()).isFalse();
        assertThat(empty.events()).isEmpty();
        assertThat(List.of(ahead, tooLarge)).allSatisfy(failure ->
                assertThat(failure).isInstanceOfSatisfying(ApiFailure.class,
                        rejected -> assertThat(rejected.code()).isEqualTo(Code.INVALID_REQUEST)));
    }

    @Test
    void partialPageStopsBeforeAGapAndMissingTailReportsTheHighWaterCursor() {
        // Arrange
        when(store.session(SESSION)).thenReturn(new Session(SESSION, PROJECT, ISSUER, "human", "fixture", "OPEN", 3, 4));
        var first = new Event(1, null, "USER_INPUT", Map.of());
        when(store.events(SESSION, 0, 11)).thenReturn(List.of(first, new Event(3, null, "USER_INPUT", Map.of())));
        when(store.events(SESSION, 1, 11)).thenReturn(List.of());

        // Act
        var prefix = service.history(CALLER, SESSION, 0, 10);
        var gap = catchThrowable(() -> service.history(CALLER, SESSION, 1, 10));

        // Assert
        assertThat(prefix.events()).containsExactly(first);
        assertThat(prefix.nextAfter()).isEqualTo(1);
        assertThat(prefix.hasMore()).isTrue();
        assertThat(gap).isInstanceOfSatisfying(HistoryGap.class,
                missing -> assertThat(missing.recoveryAfter()).isEqualTo(3));
    }

    static class InlineTransactions implements TransactionBoundary {
        boolean active;
        @Override public <T> T required(Supplier<T> operation) {
            active = true;
            try { return operation.get(); }
            finally { active = false; }
        }
    }
    private Session session(long version, String subject) {
        return new Session(SESSION, PROJECT, ISSUER, subject, "fixture", "OPEN", version, 1);
    }
}
