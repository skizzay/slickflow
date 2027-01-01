# Run a bounded agent turn

[#185](https://github.com/skizzay/slickflow/issues/185) adds an opt-in dispatcher
to the independent agent service. It takes one queued run, sends one conversation
request to its pinned llama.cpp profile, and commits the result to PostgreSQL.
The [authenticated API](agent-api.md) can submit work and read run status.
The dispatcher also works with the API disabled when an authorized internal
caller submits work. Live hosting and model qualification require the owner
inputs in the [operating contract](../requirements/agent-operating-contract.md).

## Enable dispatch

| Setting or prerequisite | Required behavior |
|---|---|
| Agent database | Apply the [agent migration](agent-persistence.md#runtime-and-migration-separation) to a disposable database or an explicitly approved target and use the restricted runtime role. The new agent V1 requires recreating earlier disposable schemas. |
| `slickflow.agent.models.enabled` | Enable the [trusted model registry](agent-model-profiles.md) and supply a qualified profile and its matching deployment manifest. Every run retains the profile revision selected at submission. |
| `slickflow.agent.dispatch.enabled` | Defaults to false in the [shared application configuration](../../agent-service/src/main/resources/application.yaml). Set true to start the dispatcher. Startup requires successful database validation and registry import. |
| `slickflow.agent.api.enabled` | Enable separately with identity and grant settings if using the remote session API. |

An idle dispatcher polls once per second. It claims the oldest eligible queued
run with the database's shared admission row, a 150-second lease and a new fence.
All instances using the same agent schema share one slot. The lease uses
PostgreSQL time. A terminal result committed with a live lease frees the slot.
Uncertain execution keeps it occupied.

## What a turn sends and stores

The initial instruction is fixed by the runtime. The current user input is the
value of a lone `message` field, or a JSON object with sorted keys for other
input maps. The agent adds the newest contiguous set of previously successful
user and assistant pairs that fits, in chronological order. It reads at most 20
pairs and sends at most 65,536 UTF-16 units across message contents. Failed or
incomplete turns are skipped. The initial path has no tool exchanges to replay.

Before sending anything, the agent commits a single inference step with its
exact ordered messages, profile UUID and fingerprint, context and output token
caps, request timeout, step limit and lease deadline. The immutable profile
revision supplies generation settings. The adapter enforces profile request and
response byte limits, passes the output cap as llama.cpp's `max_tokens`, and
bounds the HTTP exchange by both the profile timeout and the turn deadline.
Character limits bound context assembly. The configured server context and
returned token usage constrain the token budget. The dispatcher does not
pre-tokenize prompts.

A complete response with the expected model identity and valid usage becomes
an `ASSISTANT_OUTPUT` checkpoint. It stores up to 16,384 UTF-16 units and the
reported token counts, commits the step and the outbox entry, and releases
admission in the same transaction. No row lock is held during inference.
Unfenced checkpoint writes cannot update an admitted run. The current public API
exposes status and checkpoint sequence. The [events API](agent-api.md#committed-event-history-and-streaming) exposes committed assistant text.

## Failure and restart behavior

An invalid complete response, exhausted token budget, or preflight rejection
commits a sanitized `RUN_FAILED` checkpoint and releases the slot. The dispatcher
sends no tool definitions and rejects any response that requests a tool. It
never commits partial assistant text or tool intents.

An unavailable pinned profile or inference credential fails before the request
is sent, so that failure releases the slot. The model use case verifies the
persisted profile fingerprint when it resolves the profile for execution.

A timeout, interrupted transport, oversized response, or lease expiry after
preparation can leave the provider executing. The agent records
`RUN_RECONCILING` and retains admission. The original worker cannot commit after
expiry, and restart preserves uncertain admission. Cancellation records intent
while quiescence remains unknown.

When a lease expires before any inference intent commits, the dispatcher can
prove that this run never reached the provider. It records `RUN_PAUSED` with
`LEASE_EXPIRED_BEFORE_INFERENCE`, clears admission, and allows an authorized
resume. A pending cancellation settles to `RUN_CANCELLED` in this case. The
next claim uses a fresh fence. Resume rebuilds context from the original input
and committed history, without relying on a KV cache. A prepared intent with
unknown provider outcome requires evidence of quiescence before it can be
retried or released. This implementation has no provider proof for that case.

Pause during a live call waits at the safe boundary. A complete valid response
can finish the turn while pause is pending. If cancellation commits before the
provider result, a later verified completion settles cancellation without
publishing assistant output. A result that commits first stays terminal.
Restart does not reset the two-claim limit or the 300-second time budget, which
starts on the first claim. Each claim still has a lease of at most 150 seconds.
A turn can prepare one inference step. A paused run without a prepared step may
resume with an explicitly selected, authorized and qualified profile. The
checkpoint retains the previous and replacement profile IDs.

## Verification

The [isolated foundation verification](agent-persistence.md#isolated-verification)
runs JUnit 5 cases with disposable PostgreSQL and a loopback HTTP fixture for
llama.cpp's response contract. The bootstrap test starts the actual opt-in
poller, observes the committed manifest from the provider side, verifies the
bounded request and checks the result and outbox. Persistence tests cover races
between sessions and instances, fencing, expiry and rollback. These fixtures
exercise the dispatch contract without qualifying a live model.

The Maven profile `agent-coverage` adds a JaCoCo report during verification and
requires at least 95% line coverage across the agent module. Use the same
disposable PostgreSQL test environment for coverage runs. The report separates
line and branch coverage.

The poller uses a Lombok-generated constructor and instance logger. Maven runs
Lombok during compilation and excludes it from the packaged agent artifacts.
