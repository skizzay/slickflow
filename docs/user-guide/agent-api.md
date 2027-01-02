# Authenticated agent session API

Tracks [#184](https://github.com/skizzay/slickflow/issues/184), after merged
[#182](https://github.com/skizzay/slickflow/issues/182) and
[#183](https://github.com/skizzay/slickflow/issues/183), under Epic #178.
The agent exposes owned session metadata, idempotent queued-run submission and
authorized model-profile metadata through WebFlux. SlickFlow is one possible
client; the same API supports an independently operated client.

**The API is disabled by default.** The shared
[application YAML](../../agent-service/src/main/resources/application.yaml) is
exercised by startup tests. Enabling it requires an explicit external identity
contract and administrator grants. This implementation does not select an IdP,
provision accounts, expose a public listener or authorize deployment. Default
binding remains loopback. Remote hosting requires separately approved TLS and
operating decisions. No live IdP or model has been qualified by the test fixtures.

## Routes and command contract

All routes below use the `/api/agent/v1` prefix and bearer access tokens. Mutations
consume JSON. Unknown/missing fields, duplicate JSON keys, trailing documents,
wrong value types and noncanonical UUID forms are rejected. Identity, permissions,
resource IDs and replay digests are never accepted from the request body.

| Method and relative route | Input | Successful result |
|---|---|---|
| POST `/sessions` | `projectId`, nonblank single-line `title` (maximum 512); UUID `Idempotency-Key` header | 201 with `id`, initial `version`, Location and ETag |
| GET `/sessions/{id}` | Owned session UUID | 200 with ID/project/title/status/version/next sequence/current nonterminal run ID; ETag |
| POST `/sessions/{id}/runs` | `profileId`, `input` string map; UUID `Idempotency-Key` and quoted numeric `If-Match` of the session version | 202 with run/session IDs, input event sequence and initial run version; run Location and ETag |
| GET `/runs/{id}` | Owned run UUID | 200 with session/profile pin, input/checkpoint sequence, status, next action and version; ETag |
| POST `/runs/{id}/pause` or `/cancel` | Empty JSON object, UUID `Idempotency-Key` and quoted numeric run `If-Match` | 202 with run ID, accepted status and version; run Location and ETag |
| POST `/runs/{id}/resume` | Same headers and empty JSON object or optional `profileId` for a qualified replacement | 202 with run ID, accepted status and version; run Location and ETag |
| GET `/model-profiles` | `projectId` query parameter | 200 with `profiles`: qualified allowed IDs, keys, revisions and tool/JSON capability flags |

Input map limits are 128 keys, 256 units per key, 16,384 per value and 32,768 in
aggregate (Java UTF-16 units), within the overall HTTP body cap. Multiline input
is preserved as USER_INPUT content, never interpreted as system policy or caller
identity. Profile selection is an authorized UUID, never a caller-supplied URL,
model path, secret reference, executable or generation setting.

POST responses are durable acceptance receipts. Their initial resource version
is zero, including on exact replay; GET returns the current version/state. After
submission, read the session again to obtain its current ETag before a later
mutation. Submission creates QUEUED work. An enabled [dispatcher](agent-dispatch.md)
claims it asynchronously and updates the run after inference. Run controls use
the run ETag, rather than the session ETag. They require the session write grant
and ownership. A control receipt preserves the original accepted version and
status on exact replay. Read the run again to observe settlement. A conflicting
key, stale version, or invalid transition returns 409. Archive routes are a later story.

A session view's version and active-run pointer come from one PostgreSQL snapshot.
One nonterminal run per session blocks a new turn, including paused or approval
waits. The dispatcher separately enforces the global execution admission budget
across sessions and service instances.

A queued run can pause or cancel immediately. An in-flight request can enter
`PAUSING` or `CANCELLING` while the provider settles. A cancellation accepted
during reconciliation records the intent and preserves the slot while the remote
outcome is uncertain. An authorized resume queues the same paused run from its
committed state. Resume rechecks the current profile grant and qualification,
including for an explicit model change. See [dispatch and recovery](agent-dispatch.md#failure-and-restart-behavior).

## Committed event history and streaming

| Route | Cursor and response |
|---|---|
| GET `/sessions/{id}/events` | Exclusive `after` sequence (default 0), `limit` from 1 to 100 (default 50). Returns `events`, `nextAfter`, and `hasMore`. |
| GET `/sessions/{id}/events/stream` | SSE with committed sequence IDs. Use the initial `after` query or `Last-Event-ID` on reconnect. Supply only one. |

Both routes require the session read grant and ownership. The stream rechecks
authorization on every page and stops sending frames when the bearer token expires,
including frames already fetched into the current page. It reads
at most 16 events per fetch and waits for downstream demand to drain a page.
An idle connection polls at one-second intervals and sends unnumbered keepalive
comments. Disconnecting leaves the run active.

Clients should persist the highest processed sequence per session and ignore
duplicate sequences on replay. Unknown internal events preserve their position
as `REDACTED` entries. Assistant output includes committed text only. Progress
events carry no internal payload.

When the next sequence is missing, HTTP returns 410 with `HISTORY_GAP` and a
`recoveryAfter` cursor. A gap detected after streaming starts sends an
unnumbered `history-gap` event with the same code and cursor, then closes. A
client can read the current session snapshot and explicitly accept the supplied
cursor before resuming history. Missing events cannot be reconstructed from
that snapshot. No automatic retention deletion is configured.

## Authentication and application authority

The service uses Spring Security's [reactive JWT resource server](https://docs.spring.io/spring-security/reference/reactive/oauth2/resource-server/jwt.html)
with an explicitly configured signing-key endpoint and RS256. It validates exact
issuer, required audience, mandatory subject/expiry, signature and timestamps.
This implementation uses zero timestamp skew. Hosts need synchronized clocks.
Signing-key requests use bounded reactive I/O; no IdP discovery/network call is
made merely by starting the service.

The explicit settings live under `slickflow.agent.api`:

| Setting | Requirement |
|---|---|
| `enabled` | False by default; opt in only with the complete identity/grant contract |
| `issuer` | Exact trusted HTTPS issuer |
| `audience` | Required access-token audience |
| `jwk-set-uri` | Trusted HTTPS public signing-key endpoint; no embedded credentials/query/fragment |
| `allow-http-loopback-jwks` | False by default; explicit test/development opt-in permits only literal loopback HTTP signing-key endpoints |
| `max-body-bytes` | 65,536 by default; configurable between 1,024 and 65,536 |
| `grants` | Explicit subject/kind/permission/project/profile bindings; no automatic enrollment or wildcard grants |

Each grant has an exact `subject`, `kind` (USER, SERVICE or WORKER), permission
set and project entries. A project entry has its UUID and allowed profile UUID
set. At most one USER binding is supported initially. SERVICE bindings must be
explicitly scoped and own their own sessions; they cannot impersonate a user.
WORKER identities cannot use these session routes even if their token carries
session scopes. Future worker/tool routes require their own protocol/authority.

| Grant permission | Required signed token scope |
|---|---|
| SESSION_READ | `agent.sessions.read` |
| SESSION_WRITE | `agent.sessions.write` |
| PROFILE_READ | `agent.models.read` |

A trusted grant and the matching token scope are both required. Project membership
and profile selection come from administrator configuration, not token role,
project or ownership claims. Session owner issuer/subject always come from the
verified token. Reads require both project membership and exact resource ownership;
project permission alone does not permit reading another subject's session/run.
Changes to grants take effect on restart. There is no token-introspection or
revocation API here; locally valid tokens remain subject to their expiry and the
current configured grants. This is a bounded static access contract,
not a directory, enrollment API or dynamic ACL service.

The complete synthetic [HTTP fixture](../../agent-service/src/test/java/ai/slickflow/agent/session/adapter/in/http/AgentApiFixture.java)
exercises these setting names with temporary signing keys, subjects and projects.
It is test source, not production enrollment material. Tokens belong only in
Authorization headers over a protected TLS hop, never in URLs, prompts, model
configuration or Git. Authentication is stateless: no login form, HTTP Basic or
server authentication session is introduced. Token expiry/disconnect does not
archive or delete the durable agent session.

## Atomic acceptance and replay

Keys are scoped to caller issuer/subject, project and operation. Server-generated
length-framed digests cover decoded business fields; run commands also cover
session/profile identity, sorted input and expected session version. JSON field
order/escaping cannot create a different command with the same decoded content.
Malformed Unicode/NUL inputs are rejected before persistence.

Creation inserts its unique receipt first, then creates only the winning session
in one transaction. Its deferred ownership FK is checked at commit. Concurrent
identical requests return one session; a conflicting digest fails without an
orphan row. This evolves the pre-release agent V1 only, never the released
control-plane migration or runtime schema search path.

Submission rechecks current scopes/grants, ownership and profile allowlist before
replay. An existing matching receipt returns its original run identity before
checking current model availability or the old version precondition. A new command
requires qualified pinned model metadata; this lookup performs no inference and
holds no session lock. Final acceptance locks the session and rechecks receipt
and expected version, then commits USER_INPUT, QUEUED run, sequence/version,
receipt and outbox together. Failed transactions consume neither a command key
nor an event sequence. Receipts survive restart; their retention horizon remains
an owner operating gate.

```mermaid
sequenceDiagram
    participant Client as Authorized client
    participant API as Agent WebFlux API
    participant Core as Session application core
    participant Models as Qualified profile metadata port
    participant DB as Agent PostgreSQL schema
    Client->>API: Bearer token, key, expected version and user input
    API->>API: Verify JWT and bound/decode request
    API->>Core: Invoke on bounded elastic thread
    Core->>Core: Intersect scopes, grants, project and ownership
    Core->>DB: Read matching durable receipt
    alt Exact accepted replay
        DB-->>Core: Original resource identity
    else New command
        Core->>Models: Resolve allowed immutable profile (no inference)
        Models-->>Core: Pinned metadata or explicit unavailable failure
        Core->>DB: Lock session and recheck receipt/version, then commit input/run/receipt/outbox
        DB-->>Core: Durable queued run identity
    end
    Core-->>API: Acceptance receipt
    API-->>Client: 202 and resource Location (GET for current state)
```

The model registry remains separately disabled by default. Submission cannot
silently substitute a profile. Listing filters unavailable/unqualified/incompatible
allowed IDs; disabled or inaccessible model storage fails explicitly when resolution
is required. Endpoint routes, artifact/build hashes, secret references and manifest
approvals are not returned by profile listing. Capability flags describe model
compatibility, not tool or GitHub/deployment authority.

A pinned run whose snapshot or required workspace files cannot be verified
returns 409 with `WORKSPACE_UNVERIFIED` on resume. A database or filesystem
outage returns 503 with `STORAGE_UNAVAILABLE`. See the
[workspace recovery guide](agent-artifacts.md#workspace-recovery).

## Errors, limits and verification

Wrapped failures retain their causes internally. HTTP and SSE responses expose only the documented error fields.

When the API is enabled, errors contain a fixed `code` and server-generated
`requestId`, without prompts,
SQL, provider bodies or credential details. Responses use no-store caching.
Missing/invalid tokens return 401; missing grants/scopes or denied explicit project
operations return 403. Session/run ownership or project read failures are concealed
as 404. Invalid input/key/ETag returns 400, missing If-Match 428, command/version or
active-run conflict 409, oversized body 413, unsupported media 415, and unavailable
model/storage 503. Unknown API routes return bounded 404 errors. Per-principal
rate quotas and hosting capacity are not implemented by this story.

Blocking JDBC and imperative transactions run on bounded elastic threads, never
on reactive event-loop threads. HTTP tests instrument actual JDBC statement
execution to verify this. Errors and authorization failures never grant inference,
worker, repository-write, approval or deployment authority.

The existing [isolated verification](agent-persistence.md#isolated-verification)
runs JUnit 5 unit, architecture and real PostgreSQL/HTTP/JWT tests with explicit
Arrange/Act/Assert sections. Generated RSA keys and a local public-key server test
signature/issuer/audience/expiry and ownership/project isolation. Concurrency,
rollback, replay, body limits, resource versions and restart are exercised against
disposable PostgreSQL. These fixtures do not establish live IdP, TLS, revocation,
model qualification or production recovery acceptance. No live credentials or
infrastructure are used. The [operating contract](../requirements/agent-operating-contract.md)
continues to gate those choices.
