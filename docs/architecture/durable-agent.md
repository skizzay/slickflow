# Durable remote agent

Tracks [Epic #178](https://github.com/skizzay/slickflow/issues/178).
**Owner authorized story breakdown on 2026-12-27. #182 implements storage, #183 model-profile/inference foundations, #184 authenticated metadata/submission APIs, #185 opt-in single-turn execution, and #186 guarded run controls and recovery.**
See the [implementation order and dependencies](../requirements/agent-implementation-plan.md).
The [operating contract](../requirements/agent-operating-contract.md) records
confirmed requirements, accepted development defaults and unresolved owner inputs.
The storage implementation described below exists in the `agent-service` module.
Tool execution and recovery of ambiguous provider outcomes remain proposed. The Epic owns acceptance and
scope decisions. [Story delivery tooling](../user-guide/story-delivery.md)
uses advisory CI and mandatory operator validation from frozen reviewed epic code
to check native PR links and explicitly reconcile accepted merged child delivery;
it does not implement the proposed agent runtime. Repository documentation does
not authorize production changes.

## Outcome and boundaries

An authorized remote caller creates a durable session, selects a configured
llama.cpp model and resumes work after a client disconnect or service restart.
The agent owns conversation state and its bounded model/tool loop. Flowable owns
SlickFlow workflow sequencing; an agent result cannot grant approval or establish
a story merge, deployment or externally verified success.

Use a Java/Spring Boot agent service with a framework-free domain/application
core and ports for persistence, transactions, inference, tool execution,
authorization and artifacts. WebFlux HTTP/SSE, scheduling, JDBC, serialization
and llama.cpp HTTP clients are adapters. Configuration wires implementations.
Follow the [hexagonal conventions](hexagonal-control-plane.md); keep blocking
JDBC off event-loop threads and retain imperative transaction boundaries.

```mermaid
flowchart LR
    Client[Remote client] --> API[Authenticated agent API]
    SF[SlickFlow activity adapter] --> API
    API --> Core[Session and run core]
    Dispatcher[Run dispatcher] --> Core
    Core --> DB[(Existing PostgreSQL - agent schema)]
    Core --> Gateway[Model gateway]
    Gateway --> Llama[Private llama.cpp servers]
    Core --> Tools[Tool execution port]
    Tools --> Worker[Isolated execution workers]
    Worker --> Artifacts[Workspace and artifact storage]
```

The dispatcher initially shares the agent process. The service may run on an
execution host while inference runs on hardware appropriate to the selected
model. Dedicated deployment is proposed, pending capacity and operating review.
Workers receive bounded assignments through an API, not database credentials.
Untrusted job containers never receive the Docker host socket. Credential scopes,
network access, tool allowlists and execution limits are enforced outside the
model. Model output is untrusted input, including tool names and arguments.

## Development role and runtime choice

This service implements a reusable agent role behind the agent-invocation
boundary; projects do not depend on its implementation or install a dedicated
client application. A project
supplies its development objective, workflow steps and verification requirements;
trusted invocation supplies workspace, correlation and authorized tools. Another
project can use the same service with different instructions and scoped access.
See the [shared performer boundary](workflow-boundaries.md#reusable-performers-and-model-selection).

The agent implementation and inference backend have independent adapter
boundaries. The initial inference adapter targets llama.cpp as approved for this
Epic; that implementation choice does not bind the workflow's development role
to its protocol. A replacement inference adapter must be qualified against the
same inference/capability contract. No additional backend is claimed implemented.
Model selection for this service uses an authorized configured profile retained
immutably per run. Other implementations may use different selection mechanisms;
model identifiers are not automatically portable between them. Workflow adapters must report unsupported choices rather than
silently substitute models or switch runtimes. Profile/run pinning complements
workflow-instance version pinning; it does not replace it.

A development role does not carry repository credentials. Publication, when
explicitly authorized, uses a bounded trusted tool adapter with automatic machine
authentication and scoped short-lived tokens. Private keys and bootstrap secrets
remain outside project instructions/model context. Initial tool allowlists and
operating gates still apply; documenting publication does not grant a write tool.
Human review and merge approval are independent of agent completion evidence.

The service-wide one-active-run budget is a capacity constraint on this runtime.
It does not impose one workflow instance per definition: several independent
instances can wait for separately authorized activity execution. Static lifecycle
registration/activation requires no live agent service. The workflow bridge still
waits for accepted lifecycle/execution delivery and its existing prerequisites.

## PostgreSQL ownership and logical schema

Reuse the existing database with a dedicated `agent` schema, a migration owner,
a DML-only runtime role and a bounded separate connection pool. Do not alter the
control plane's datasource search path, existing schema grants or Flowable tables.
Do not reuse its runtime credentials. No cross-schema foreign keys or writes into
SlickFlow/Flowable internals: workflow/job references are opaque correlation IDs.
See [existing persistence ownership](control-plane-persistence.md).

The #182 foundation has its own explicit migration entry point and agent V1;
runtime startup validates existing history and privileges without migration.
The released control-plane V1 and Flowable history are not replayed or repaired.
Before the first agent release, agent V1 evolves directly on disposable databases.
Production schema ownership, grants, shared capacity and hosting remain gated;
see the [foundation user guide](../user-guide/agent-persistence.md).

The following is a logical schema specification, not executable SQL. Entity IDs
are UUIDs, timestamps are timezone-aware, and sequences/versions/fences are
64-bit integers. Foreign keys enforce local ownership. Requiredness and transition
constraints must be made executable with the implementing migration and tests.

| Table | Key fields and responsibility |
|---|---|
| `session` | ID, project ID, owner issuer/subject, title, workspace ID, OPEN/ARCHIVED status, version, next event sequence, timestamps |
| `model_profile_revision` | ID, profile key, revision, immutable validated nonsecret configuration, digest, creation time |
| `run` | ID, session ID, input event sequence, profile revision, instruction/tool-policy revisions, status, next action, checkpoint sequence, version, lease owner/expiry, fence, persisted budgets, optional workflow/job/attempt correlation |
| `dispatch_admission` | Singleton service-wide admission record with current run, lease owner, expiry and monotonic fence |
| `event` | Session ID and sequence, optional run ID, type, payload schema version, bounded JSONB payload or artifact reference, timestamp |
| `step` | ID, run ID, ordinal, attempt, inference/tool kind, status, exact input manifest reference, result reference, timestamps |
| `tool_call` | ID, step ID, tool name/version, validated argument reference, stable operation key, execution reference, status, result/evidence reference |
| `context_snapshot` | ID, session ID, covered event sequence, summary artifact reference, source manifest, summarizer profile revision |
| `artifact` | Project ID and opaque artifact UUID, SHA-256 digest, byte size and creation time. The runtime can insert and read metadata. |
| `context_snapshot` | Immutable snapshot provenance with a session event range, bounded source manifest, same-project artifact and pinned summarizer profile revision. |
| `run_workspace` | Immutable run/project pairing, repository, commit, branch, generation and same-project snapshot artifact. |
| `command_receipt` | Caller issuer/subject, operation, idempotency key, request digest, resulting resource IDs, durable response status/reference |
| `outbox` | ID, aggregate ID, event type, bounded payload/reference, delivery status, retry metadata |

Use relational columns for identity, ordering, ownership and execution state;
JSONB holds versioned message bodies and validated configuration. Large outputs,
workspace snapshots and files live in artifact storage with controlled access.
Artifact promotion precedes committing its reference; orphan cleanup handles
uploads left behind by failed database commits.

Required constraints and indexes:

- Event primary key is session ID plus sequence. Allocate sequences under the
  session row lock, never by selecting the current maximum.
- Composite references ensure event runs and run checkpoints belong to the same
  session. The input points to the committed user event. Nullable run linkage
  allows user input to be inserted before its run within the same transaction.
- Unique step identity is run ID, ordinal and attempt. Tool operation keys remain
  stable across transport retries and result recovery, rather than changing on
  each execution attempt.
- A partial unique index permits one nonterminal run per session, including
  paused, waiting-approval and reconciling states. New turns during an active run
  are rejected initially; queued turns and branching conversations are excluded.
- The singleton dispatch-admission record represents a separate service-wide
  one-active-run limit. Every service instance uses the same persisted record;
  instance-selected keys or local semaphores cannot partition or bypass the limit.
  A nullable current-run reference, lease and fence participate in atomic
  admission, checkpoint and release transactions. Per-session uniqueness does not enforce
  this service-wide limit.
- Profile key/revision and command caller/operation/idempotency key are unique.
  Retain command receipts for the documented retry horizon; expired keys must
  fail explicitly rather than silently authorize a second external operation.
- Status vocabulary, valid lease fields and nonnegative counters/budgets have
  checks. Index claimable runs by state/eligibility time, events by session/sequence,
  unresolved tools by run/status and outbox entries by delivery eligibility.

Commit events, checkpoint/version changes and outbox records atomically. Do not
hold a transaction or row lock during inference, remote calls or tool execution.
The database is authoritative; notifications are only wake-up hints. Event and
artifact retention must preserve live checkpoint/context dependencies. Shared
database capacity and availability are an explicit tradeoff, not workload isolation.

## Implemented storage foundation (#182)

`agent-service` is an independent Spring Boot module with no control-plane or
Flowable dependency. `session.domain` and `session.application` are framework-free;
`AgentSessions` is the trusted internal input port, `AgentStore` and
`TransactionBoundary` are outbound ports, and `session.adapter.out.persistence`
provides JDBC/JSON and imperative transactions. `config` wires the implementations,
bounded pool, migration validation and default-deny/health WebFlux security.
#184 adds the separately gated authenticated session adapters. Architecture
tests enforce these dependency directions. Database health work uses Actuator's
reactive adaptation of its blocking contributor. No background run executor is installed; session routes require #184's explicit
identity/grant activation.

The physical tables installed by the independent agent migration are:

| Physical table | Implemented invariant |
|---|---|
| `agent_session` | Immutable project/owner identity, OPEN/ARCHIVED state, version and next sequence |
| `model_profile_revision` | Unique key/revision; immutable bounded nonsecret configuration and digest |
| `agent_run` | Pinned profile/input identity, same-session event references, one nonterminal run per session, checkpoint/version |
| `session_event` | Immutable session/sequence key, same-session run ownership, versioned JSONB string-map payload |
| `run_step` | Unique run/ordinal/attempt with immutable identity; execution deferred |
| `command_receipt` | Immutable caller/project/operation/key, digest and committed resource identity |
| `outbox` | Same-session event/run reference and immutable notification identity/payload; publication deferred |

The session row lock allocates sequences for both submission and checkpoints.
Submission atomically inserts a QUEUED run, USER_INPUT event, replay receipt and
outbox entry. Checkpoints require the current run version and a nonterminal state,
then atomically append an event, advance the run and add an outbox entry.
Rollback restores the sequence counter too. These storage operations do not
implement authenticated user commands, inference transitions or permission to
execute. Composite foreign keys and restricted grants enforce ownership and
immutability even across restarts. No database lock spans an external call.

Agent V1 seeds one `dispatch_admission` row with a free slot and fence zero. The runtime role can
read and update this row. An occupied slot requires a run, lease owner, expiry
and positive fence. The #185 dispatcher claims the slot and transitions an eligible run in a single
transaction. It commits one immutable inference intent with the ordered messages,
profile fingerprint, step/token limits and deadline before calling the provider.
The JDBC dispatch adapter owns lease and fence enforcement. It uses the session
adapter's locks and checkpoint writer so both paths apply the same event sequence
and outbox rules.
Artifact storage and guarded workspace recovery are implemented for the managed local adapter.
Tool-policy pins, context summaries and tool calls remain proposed.
See the [dispatch guide](../user-guide/agent-dispatch.md) for configuration and bounds.
See the [isolated verification and operating limits](../user-guide/agent-persistence.md).

## Model registry and inference

The #183 implementation adds a separate framework-free `model` core and input/
outbound ports, strict administrator YAML loader, immutable JDBC profile store,
bounded HTTP inference adapter and explicit qualification utility. Models are
**disabled by default**. Enabling a trusted registry imports revisions after
runtime database validation but makes no startup inference/qualification call.
The [authenticated session API](../user-guide/agent-api.md) is implemented in #184,
disabled by default. #185 adds a separately enabled dispatcher for text turns. See the
[model profile and qualification guide](../user-guide/agent-model-profiles.md)
for implemented fields, tested fixture source, credential/capacity boundaries
and the distinction between a protocol probe and owner-approved live deployment.

Each call binds the stored profile fingerprint and configured endpoint origin to
an approved trusted deployment attestation. The adapter validates model identity,
response bounds/usage and a restricted closed tool schema; it neither substitutes
models nor executes tools. Qualification is an explicit operator action and
produces evidence without changing approval. No live model is selected or
qualified by fixtures. Deployment artifact integrity still requires independent
operator verification; a returned model name is not artifact attestation.

Administrators manage a trusted YAML registry, imported as immutable profile
revisions. Callers select authorized profile keys; they cannot supply arbitrary
URLs, executable server arguments, model paths or secret values.

| Profile field group | Required identity or limit |
|---|---|
| Routing | Trusted endpoint alias and served model identifier |
| Artifacts | GGUF digest, quantization and optional adapter digests |
| Compatibility | llama.cpp build, chat-template digest and tool-call adapter version |
| Capacity | Effective context budget, output-token cap and concurrency allocation |
| Generation | Sampling settings, stop rules, deadlines and bounded retries |
| Capabilities | Qualified tool calling, structured output and supported modalities |
| Credentials | Runtime-resolved secret reference, never secret material |

Initially run one llama-server per loaded model and allocate bounded capacity
before dispatch. A failed/missing profile leaves work queued or fails with a clear
availability result; never substitute a different model silently. Router mode,
automatic loading/eviction and model training are outside initial scope.

llama-server documents OpenAI-compatible chat completions, tool use and prompt
cache facilities. Compatibility is build/model/template-specific: pin the build,
verify deployment identity against its trusted manifest and qualify each profile
with representative calls. Do not assume a model name returned by an endpoint
proves artifact identity. See the [upstream server documentation](https://github.com/ggml-org/llama.cpp/blob/master/tools/server/README.md).

Pin profile, instructions and tool policy per run. Switch models between runs;
an explicit model change while paused requires a recorded transition, rebuilt
context and capability revalidation. Never migrate an in-flight generation.

## Remote API and access

The implemented create/read/submission routes use `/api/agent/v1`, disabled by
default until trusted identity settings and grants are configured. See the
[agent API guide](../user-guide/agent-api.md) for precise input/version/replay and
authorization behavior. Authentication uses an external OAuth2/OIDC
provider and TLS. Validate issuer, audience and expiry, then enforce project
membership and resource ownership in application policy. User, SlickFlow-service
and worker identities have distinct permissions. Session ownership is not workflow,
repository-write, deployment or approval authority. Keep inference and management
endpoints private behind the service's trusted network/authentication boundary.

| Method and relative path | Contract | Status |
|---|---|---|
| POST `/sessions` | Create an owned project session | Implemented #184 |
| GET `/sessions/{id}` | Read metadata, current run and resource version | Implemented #184 |
| POST `/sessions/{id}/runs` | Atomically append user input and enqueue a pinned run | Implemented #184 |
| GET `/runs/{id}` | Read durable status/checkpoint and resource version | Implemented #184 |
| POST `/runs/{id}/pause` | Request a safe pause | Implemented #186 |
| POST `/runs/{id}/resume` | Resume eligible paused work under current authority | Implemented #186 |
| POST `/runs/{id}/cancel` | Request cancellation and verified cleanup | Implemented #186 |
| GET `/sessions/{id}/events` | Paginated committed history | Implemented #187 |
| GET `/sessions/{id}/events/stream` | Authenticated SSE with committed sequence IDs | Implemented #187 |
| GET `/model-profiles` | List caller-authorized profiles without secrets | Implemented #184 |

Mutations require an idempotency key; state-sensitive commands also require the
expected resource version. Same key/content returns the stored receipt; different
content conflicts. Run submission returns 202; session creation returns 201, both with a Location
and initial version. Run submission requires the session If-Match precondition.
Request sizes and event pages are bounded. Rate quotas remain proposed.
Map malformed input to 400, unauthenticated to 401, unauthorized to 403 or
non-disclosing 404, state/replay conflicts to 409, oversize to 413, throttling to
429 (proposed quotas), missing version preconditions to 428, and temporary service failure to 503. Errors expose a stable code and request
ID without SQL, prompts, credentials or internal exceptions.

The internal history use case checks the session read grant and ownership before
reading an ordered page. It uses an exclusive session sequence cursor, caps a
page at 100 events and uses one lookahead row. It exposes user input and
assistant text and removes internal payloads from progress events. Unrecognized
events preserve their sequence as redacted entries. The WebFlux adapter uses
the same use case for JSON and SSE, off the event-loop threads. See the
[consumer event contract](../user-guide/agent-api.md#committed-event-history-and-streaming).

SSE event IDs are committed session sequence numbers; reconnect supports
`Last-Event-ID` and repeats authorization. Retention gaps return an explicit
history-gap response with a recoverable snapshot/history cursor. Events expose
committed messages and progress, never private model reasoning or sensitive raw
logs. Token drafts are excluded initially. Disconnect does not cancel work.

## Execution and session resume

Run states are QUEUED, RUNNING, PAUSING, PAUSED, WAITING_APPROVAL, RECONCILING,
CANCELLING, SUCCEEDED, FAILED and CANCELLED. The last three are terminal.
Next action is separate: request inference, dispatch tool, await result or finalize.
Budgets bound steps, tokens, wall time, tool duration and remediation/retry count;
persist consumption so restart cannot reset limits.

### Session and run state charts

The agent service owns these lifecycles and session recovery. SlickFlow is one
client: it selects the agent, submits work and retains session/run references.
Its workflow recovery observes or resumes the existing agent run through the
agent API; it does not rebuild conversation state or create a replacement run
merely because a connection was lost. Other authorized clients use the same
contract without a SlickFlow runtime dependency.

These are non-executable architecture models. **#182 implements session storage/atomic checkpoints, and #184 exposes
authenticated creation/read/queued-submission routes. #185 implements the
lease-guarded claim, inference checkpoint, terminal failure and uncertain-result
transitions. #186 implements pause, resume, cancellation and recovery when no
inference intent was committed.** Archiving, verified recovery of ambiguous
provider outcomes, and tool-related transitions remain proposed.

Arrow labels name the triggering command or observed event and, after a slash,
the committed outcome where useful. Labels are conceptual event descriptions,
not a new wire-event enumeration. `USER_INPUT` is the concrete event type already
written by submission. The dispatcher emits `ASSISTANT_OUTPUT`, `RUN_FAILED`
or `RUN_RECONCILING`.
Rejected commands append no event or state change. An exact command replay returns
its existing receipt without repeating a transition.

#### Session lifecycle

A session remains OPEN while its runs are queued, executing, paused or terminal.
Run completion does not close the session; another turn may start after its prior
run is terminal. The proposed archive operation requires no nonterminal run or
unresolved execution/effect. It preserves readable history and never implicitly
cancels work. Reopening archived sessions and deleting history are outside this
initial contract.

```mermaid
stateDiagram-v2
    [*] --> OPEN: create accepted / session row committed
    OPEN --> OPEN: turn accepted / USER_INPUT and QUEUED run committed
    OPEN --> OPEN: read, reconnect or restart / retain session identity
    OPEN --> ARCHIVED: archive accepted when idle / archive checkpoint committed
    ARCHIVED --> ARCHIVED: history read or reconnect / retain archived state
    note right of OPEN
        Creation and queued submission are implemented storage operations.
        A live run blocks another turn in the same session.
    end note
    note right of ARCHIVED
        Proposed archive management.
        History remains durable; no execution starts here.
    end note
```

Creation currently inserts a session row without consuming an event sequence or
emitting a session-created event. The archive checkpoint in the chart is proposed,
not an event emitted by #182. Client disconnect changes neither session state nor
run state. A service restart preserves the session row; recovery of interrupted
active runs follows the separate reconciliation chart below.

#### Run lifecycle: normal progress and safe pause

QUEUED means durable accepted work, not permission to execute. A dispatcher must
atomically acquire service-wide admission, a lease and a fresh fence before the
RUNNING transition. Step results update the checkpoint/next action while remaining
RUNNING; inference and tool execution are not separate run statuses. A safe pause
or approval wait releases admission only after verified quiescence. Resuming the
same run returns it to QUEUED for revalidation and fresh admission, preserving its
identity, history, pinned configuration and consumed budgets.

```mermaid
stateDiagram-v2
    [*] --> QUEUED: submission committed / USER_INPUT
    QUEUED --> RUNNING: committed admission, lease and fence
    QUEUED --> PAUSED: pause accepted before execution / safe pause committed
    QUEUED --> FAILED: permanent admission or configuration failure committed
    RUNNING --> RUNNING: validated inference or tool result / checkpoint committed
    RUNNING --> PAUSING: pause accepted / pause intent committed
    PAUSING --> PAUSED: in-flight work settled / safe pause committed
    PAUSING --> SUCCEEDED: final result wins at safe boundary / completion committed
    RUNNING --> WAITING_APPROVAL: approval required at safe boundary / wait committed
    PAUSED --> QUEUED: resume authorized / continuation queued
    WAITING_APPROVAL --> QUEUED: required approval verified and resume authorized
    RUNNING --> SUCCEEDED: validated complete response / ASSISTANT_OUTPUT
    RUNNING --> FAILED: known rejection or exhausted budget / RUN_FAILED
    note right of RUNNING
        Service-wide admission, live lease, fence and version guard writes.
        External calls occur outside the checkpoint transaction.
    end note
    note right of WAITING_APPROVAL
        Waiting creates no approval authority.
        Resume rechecks current policy, workspace and assignment validity.
    end note
```

SUCCEEDED, FAILED and CANCELLED are terminal. They have no resume or retry edge;
a new authorized turn creates a new run. #185 implements the direct queued,
running and terminal path. Cancellation and interruption paths are
shown separately to keep the normal progression readable; both views describe
the same persisted run, not two state machines.

#### Run lifecycle: cancellation and interrupted execution

A lease timeout or process crash is a reason to reconcile, not evidence that an
executor stopped. Recovery retains the service-wide slot while execution or its
effects remain active or uncertain. A safe continuation can be queued only after
establishing old-executor quiescence, recovering results or authorizing a safe
retry, and committing the corresponding checkpoint. The next claim must acquire
fresh admission/lease/fence. A pending pause or cancellation intent survives
reconciliation and determines the safe destination.

```mermaid
stateDiagram-v2
    QUEUED --> CANCELLED: cancellation accepted / no execution or cleanup outstanding
    RUNNING --> CANCELLING: cancel accepted / cancellation intent committed
    PAUSING --> CANCELLING: cancel accepted / supersede pending pause
    PAUSED --> CANCELLED: cancel accepted / no inference or cleanup outstanding
    WAITING_APPROVAL --> CANCELLING: cancel accepted / verify required cleanup
    CANCELLING --> CANCELLED: stop and cleanup verified / cancellation committed
    RUNNING --> PAUSED: pre-inference lease expiry or unverified workspace / RUN_PAUSED
    CANCELLING --> CANCELLED: lease expired before inference intent / RUN_CANCELLED
    RUNNING --> RECONCILING: lease expired after intent or inference uncertain / RUN_RECONCILING
    PAUSING --> RECONCILING: interrupted pause or uncertain in-flight outcome
    CANCELLING --> RECONCILING: interrupted stop or uncertain cleanup
    RECONCILING --> RECONCILING: outcome unknown / retain admission and escalate
    RECONCILING --> RECONCILING: cancel accepted / retain pending cancellation intent
    RECONCILING --> QUEUED: safe continuation verified / recovery checkpoint committed
    RECONCILING --> PAUSED: pause intent satisfied and quiescence verified
    RECONCILING --> CANCELLED: cancellation intent satisfied and cleanup verified
    RECONCILING --> SUCCEEDED: final result recovered and quiescence verified
    RECONCILING --> FAILED: unrecoverable failure and quiescence verified
    note right of RECONCILING
        Never blindly replay an ambiguous external effect.
        Lease expiry alone does not release capacity or permit replacement execution.
    end note
```

The recovery arrows describe transitions committed after storage becomes available;
a crash or lost connection cannot itself append an event. A cancel racing with an
already committed terminal result conflicts; reading the run returns that result.
CANCELLING acknowledges intent; only CANCELLED confirms verified cleanup. Normal
step completion during a pending pause may finish the run at the safe boundary;
a failure or ambiguous outcome must settle through reconciliation before choosing
a terminal destination.

| Trigger or event | Durable effect and implementation status |
|---|---|
| Session creation accepted | #182 inserts OPEN metadata; no session-created event is currently emitted. |
| Turn submission committed | #182 inserts `USER_INPUT`, QUEUED run, pinned profile/input identity, receipt and outbox atomically. |
| Internal checkpoint committed | #182 appends the event, advances checkpoint/version and adds outbox. Admitted runs require #185 lease guards. |
| Pause, resume or cancel accepted | #186 commits the control checkpoint and replay receipt together. Pending controls preserve admission until a safe boundary. Archive is proposed. |
| Validated inference result or known failure | #185 commits the checkpoint, outbox and admission release together. Tool progress is proposed. |
| Lease expiry or uncertain inference outcome | #186 can pause or cancel and release only when expiry precedes a committed inference intent. After intent, uncertain results retain admission for verified recovery. |
| Read, reconnect or exact command replay | Preserve state and history; replay returns the stored receipt and appends no duplicate event. |

The accepted initial capacity is one active run across all sessions and instances
of the agent service sharing the agent schema. #185 locks the singleton
admission row, checks its current owner and commits the selected run's claim,
lease and fence in one short transaction. Competing dispatchers cannot admit
different sessions concurrently. Claiming another run requires a free slot.

Queued work consumes no admission slot. A claimed run retains the slot through
RUNNING, PAUSING and CANCELLING, and while RECONCILING has active or uncertain
inference, tool execution or external effects. Lease expiry, process failure or
an unknown outcome never releases it automatically. Release capacity only after
verified quiescence and the corresponding checkpoint commit. A safely PAUSED or
WAITING_APPROVAL run may release it once no execution/effect remains outstanding;
its resume must reacquire service-wide admission. Per-session nonterminal
uniqueness remains in force even when its service-wide slot is released.

The first turn implementation performs steps 1 and 2, assembles a bounded
history of complete pairs in step 3, then commits one complete text response or
a sanitized failure in step 4. Tool work and recovery continuation remain
proposed.

1. Persist user input, queued run, pinned configuration and receipt together.
2. Acquire service-wide admission and claim eligible work in one short transaction
   with a lease and increasing fence.
3. Assemble and persist an input manifest from instructions, task summary,
   relevant history, recent messages and unresolved tool exchanges.
4. Call inference outside the transaction. Validate complete output before
   committing the assistant message, tool intents and next checkpoint together.
5. Authorize tools separately, persist dispatch intent and assign bounded work.
   Initially execute tool calls sequentially; parallel tools need explicit policy.
6. Commit recovered/verified tool results and advance or finish the bounded loop.

Every checkpoint write checks the current fence, live lease and expected version.
Server/database time determines expiry. Dispatchers use bounded claims and
reconciliation; lease expiry is not permission to duplicate execution. A database
fence rejects stale commits but cannot stop an external system that lacks fencing.
Before replacement tool execution, establish that the old executor is quiescent.

```mermaid
flowchart TD
    A[Expired active run] --> B[Reconcile and fence old writer]
    B --> C{Outstanding external operation?}
    C -->|Yes| D[Inspect operation and execution evidence]
    D --> E{Outcome known and old executor quiescent?}
    E -->|No| F[Remain reconciling and escalate]
    E -->|Yes| G[Commit recovered result or authorized retry]
    C -->|No| H[Rebuild context from committed checkpoint]
    G --> H
    H --> I[Acquire new execution lease]
    I --> J[Continue next permitted step]
```

| Interruption | Required recovery |
|---|---|
| Inference interrupted before preparation | Pause and release, then reconstruct context on an authorized resume if budgets permit. |
| Inference outcome unknown after preparation | Retain admission. Recovery requires evidence the old request is quiescent before any replacement. |
| Tool dispatch uncertain | Inspect stable operation key and execution identity before retry |
| Tool effect succeeded but result commit lost | Recover evidence/result from the external system |
| Non-idempotent effect remains ambiguous | Stay RECONCILING; escalate rather than replay |
| Client loses committed command response | Return the stored receipt without repeating work. |
| Cache lost or incompatible | Reconstruct context from durable records |
| Workspace missing or changed unexpectedly | Block workspace-dependent execution until verified recovery |

Pause/cancel acceptance is distinct from completion. Pause stops at a safe
boundary after settling in-flight work. Cancellation attempts bounded stop/reap
and reconciliation; CANCELLED is recorded only after required cleanup is known.
If completion wins the state transaction, a later cancel reports the terminal
result. User resume rechecks access, policy, workspace, outstanding operations
and any upstream assignment/approval validity. It cannot revive a cancelled run,
expired SlickFlow assignment or invalid approval. There is no automatic approval
endpoint or model-generated authorization in this proposal.

## Context, artifacts and privacy

PostgreSQL persists immutable snapshot provenance and validates the range
endpoints against the session journal. Exact manifest coverage and snapshot
selection belong to the compaction service and remain pending.

Retain the authoritative event history and create versioned summaries with exact
source coverage. Summaries preserve goals, decisions, completed/outstanding work
and artifact references; they are not evidence of approvals or external effects.
Preserve whole tool-call/result relationships. Reserve context for instructions,
current input, pending operations and output before adding older history. If
required context cannot fit, compact explicitly or stop for an authorized profile
change; do not silently discard required instructions or unresolved effects.

Workspace identity includes repository/commit, branch, generation and snapshot
references for required uncommitted changes. Conversation recovery does not
recover lost files. Artifact access uses project authorization; define retention,
deletion, encryption and backup/restore responsibilities before hosting. Store
minimum necessary content, redact before persistence and exclude credentials and
private model reasoning. Public evidence contains only sanitized fixtures.

The #188 local adapter serializes publication and orphan removal with a
transaction-scoped PostgreSQL lock per artifact. The artifact core owns its
transaction port. Configuration wires it to a JDBC adapter. The local write and rename
precede the metadata insert; no remote store call is involved. A verified
snapshot can be restored into a managed run directory. Resume and dispatch
recheck the immutable pin, manifest digest, marker, and required file bytes
before continuing. See the [artifact and workspace guide](../user-guide/agent-artifacts.md).

KV/prompt caches are optional disposable acceleration, keyed by exact rendered
prompt plus compatible artifact/runtime/template/settings identity and security
boundary. Cache restore failure falls back to context reconstruction. Cache data
has the same sensitivity as prompts and receives access/retention controls.

## SlickFlow integration, dependencies and exclusions

A SlickFlow activity submits immutable workflow/job/attempt/fence correlation,
approval references and bounded capabilities. Validate current assignment authority
before accepting work and before each effect; client-supplied IDs grant nothing.
Durable outbox delivery and idempotent result acceptance bridge service boundaries;
there is no distributed transaction or claim of atomic cross-service completion.
Flowable advances only after its own verified guards accept a result. Preserve the
[worker recovery contract](../requirements/worker-protocol.md) and
[workflow ownership](workflow-boundaries.md).

Conversation/inference delivery can be independent of workflow activation.
Integration depends on accepted contracts and merged delivery under
[#129](https://github.com/skizzay/slickflow/issues/129) and
[#130](https://github.com/skizzay/slickflow/issues/130), plus required worker
dispatch/recovery capabilities. Proposed documents are not implemented dependency
evidence. This Epic does not reprioritize those goals or authorize deployment.

Excluded initially: new identity infrastructure, arbitrary client inference
endpoints, automatic model selection/fallback, model training, router/cache
infrastructure, token streaming, conversation forks, multi-agent delegation,
exactly-once external effects, autonomous merges/deployments and full issue-to-PR
automation. Production database changes and deployment require separate owner authorization.

## Owner decisions and implementation verification

The owner authorized child stories for the full proposed capability. Story #180's
[operating contract](../requirements/agent-operating-contract.md) records service
deployment, ownership, initial models/hardware, capacity, tool and retention
choices, including the status of each decision; affected behavior remains blocked
until its corresponding gate is resolved. The
implementation plan orders independently reviewable outcomes while keeping atomic
checkpoint/reconciliation invariants with their failure tests. Story branches start
from the epic branch; final epic integration still requires human approval.

Implementation must verify isolated PostgreSQL migrations/roles, transactional
rollback, restart, concurrent claims, stale fences, conflicting replays,
cross-project access, SSE reconnect/gaps, model-profile pinning/capabilities,
context reconstruction without caches and workspace loss. Exercise service-wide
admission with competing instances and different sessions, retained capacity for
uncertain effects, safe release and resume reacquisition. Inject crashes before
and after external dispatch, effect completion and result commit. Test pause,
cancel/completion races, unknown effects and durable outbox redelivery. Never use
the live database or secrets as test fixtures. Exact executable SQL/YAML/command
examples must share tested source when introduced; this proposal contains none.

Operational acceptance additionally requires reviewed capacity, backup/restore,
retention and security decisions. Proposed behavior is not verified until those
checks and the relevant implementation evidence exist.
