package ai.slickflow.agent.session.application;

import ai.slickflow.agent.session.application.port.in.DispatchTurns;
import ai.slickflow.agent.session.application.port.out.TransactionBoundary;
import ai.slickflow.agent.session.application.port.out.WorkspaceReadiness;
import ai.slickflow.agent.session.application.port.out.TurnInference;
import ai.slickflow.agent.session.application.port.out.TurnStore;
import ai.slickflow.agent.session.domain.AgentState.Unavailable;
import ai.slickflow.agent.session.domain.ApiFailure;
import ai.slickflow.agent.session.domain.TurnExecution.Claim;
import ai.slickflow.agent.session.domain.TurnExecution.Context;
import ai.slickflow.agent.session.domain.TurnExecution.Failure;
import ai.slickflow.agent.session.domain.TurnExecution.Intent;
import ai.slickflow.agent.session.domain.TurnExecution.Message;
import ai.slickflow.agent.session.domain.TurnExecution.Output;
import ai.slickflow.agent.session.domain.TurnExecution.Profile;
import ai.slickflow.agent.session.domain.TurnExecution.Rejected;
import ai.slickflow.agent.session.domain.TurnExecution.Role;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
public final class TurnDispatcher implements DispatchTurns {
    private static final String INSTRUCTION = "Respond to the user's request.";
    private static final int MAX_CONTEXT_CHARS = 65536;
    private static final int MAX_OUTPUT_CHARS = 16384;

    private final TurnStore store;
    private final TransactionBoundary transactions;
    private final TurnInference inference;
    private final UUID owner;
    private final WorkspaceReadiness workspaces;

    @Override public boolean dispatchOnce() {
        var claim = transactions.required(() -> store.claim(owner));
        claim.ifPresent(this::execute);
        return claim.isPresent();
    }

    private void execute(Claim claim) {
        try {
            workspaces.verify(claim.run().id());
        } catch (ApiFailure failure) {
            if (failure.code() == ApiFailure.Code.STORAGE_UNAVAILABLE) throw new Unavailable(failure);
            if (failure.code() != ApiFailure.Code.WORKSPACE_UNVERIFIED) throw failure;
            fail(claim, Failure.WORKSPACE_UNVERIFIED);
            return;
        }
        var context = transactions.required(() -> store.context(claim));
        if (context.input().isBlank()) {
            fail(claim, Failure.EMPTY_INPUT);
            return;
        }
        if (context.input().length() > MAX_CONTEXT_CHARS - INSTRUCTION.length()) {
            fail(claim, Failure.INPUT_BUDGET);
            return;
        }
        Profile profile;
        try {
            profile = inference.resolve(claim.run().profileRevisionId());
        } catch (Rejected rejected) {
            fail(claim, Failure.MODEL_UNAVAILABLE);
            return;
        }
        if (!claim.run().profileRevisionId().equals(profile.id())) {
            fail(claim, Failure.MODEL_UNAVAILABLE);
            return;
        }

        var intent = new Intent(UUID.randomUUID(), profile, messages(context), claim.deadline());
        // The store reserves five seconds beyond the provider timeout using DB time.
        // Count from before preparation so a slow commit cannot extend the call budget.
        long callDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(intent.maximumCallWindowMillis());
        if (!transactions.required(() -> store.prepare(claim, intent))) {
            fail(claim, Failure.WALL_TIME_BUDGET);
            return;
        }
        Output output;
        try {
            output = inference.complete(intent, callDeadline);
        } catch (Rejected rejected) {
            fail(claim, rejected.reason());
            return;
        }
        var failure = validate(profile, output);
        if (failure != null) {
            fail(claim, failure);
            return;
        }
        transactions.required(() -> {
            store.succeed(claim, intent, output);
            return null;
        });
    }

    private void fail(Claim claim, Failure failure) {
        transactions.required(() -> {
            store.fail(claim, failure);
            return null;
        });
    }

    private static List<Message> messages(Context context) {
        var history = new ArrayDeque<Message>();
        int remaining = MAX_CONTEXT_CHARS - INSTRUCTION.length() - context.input().length();
        for (var turn : context.recentNewestFirst()) {
            int cost = turn.user().length() + turn.assistant().length();
            if (cost > remaining) break;
            history.addFirst(new Message(Role.ASSISTANT, turn.assistant()));
            history.addFirst(new Message(Role.USER, turn.user()));
            remaining -= cost;
        }
        var messages = new ArrayList<Message>(history.size() + 2);
        messages.add(new Message(Role.SYSTEM, INSTRUCTION));
        messages.addAll(history);
        messages.add(new Message(Role.USER, context.input()));
        return messages;
    }

    private static Failure validate(Profile profile, Output output) {
        if (output.promptTokens() < 0 || output.completionTokens() < 0
                || output.promptTokens() > profile.contextTokens()
                || output.completionTokens() > profile.maxOutputTokens()
                || output.completionTokens() > profile.contextTokens() - output.promptTokens())
            return Failure.TOKEN_BUDGET;
        var content = output.content();
        if (output.hasToolCalls() || content == null || content.isBlank() || content.length() > MAX_OUTPUT_CHARS
                || content.indexOf(0) >= 0 || !StandardCharsets.UTF_8.newEncoder().canEncode(content))
            return Failure.INVALID_OUTPUT;
        return null;
    }
}
