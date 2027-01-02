# Agent persistence foundation

Tracks [#182](https://github.com/skizzay/slickflow/issues/182), dependent on merged
[#180](https://github.com/skizzay/slickflow/issues/180) and
[#181](https://github.com/skizzay/slickflow/issues/181), in Epic #178.
The `agent-service` Maven module provides internal session storage and a health
endpoint. The separate [model-profile foundation](agent-model-profiles.md) adds
trusted registry/provider ports, disabled by default. The separate
[authenticated API](agent-api.md) adds gated session metadata and queued submission.
The separate [dispatcher](agent-dispatch.md) runs bounded text turns when enabled.
Agent V1 seeds one shared, initially empty admission row. The runtime role can
read and update it. The guarded run controls persist their receipts and preserve
the first claim's deadline and attempt count. Tool execution and live hosting
remain separate work.
See the [architecture](../architecture/durable-agent.md), its
[session/run state charts and transition events](../architecture/durable-agent.md#session-and-run-state-charts), and
[operating gates](../requirements/agent-operating-contract.md).

## Isolated verification

With Docker Engine and Compose available, run the exact tested entry point:

```sh
./scripts/verify-agent-foundation.sh
```

The script creates a uniquely named Compose project, uses the repository's Java 21
Maven builder and PostgreSQL fixture, runs the agent module's tests, and removes
only that project's containers and volumes on success or failure. Tests create
and drop their own databases and roles. Do not point the fixture environment
variables at an existing service. The full repository bootstrap verification also
includes this module; the PostgreSQL 18 regression overlay applies to both modules.

The agent module pins JUnit 5 independently of the parent Boot test defaults.
Its Java tests use explicit Arrange, Act and Assert comment sections. Core/domain
unit tests run without PostgreSQL; service unit tests use MockitoExtension with
annotated collaborators. Separate integration tests exercise real PostgreSQL
transactions, constraints, grants, restart and HTTP health; they are not counted
as isolated unit tests. See the [test sources](../../agent-service/src/test/java/ai/slickflow/agent).

## Runtime and migration separation

The module produces separate runtime and migration JARs through its tested Maven
configuration. Agent images and a hosting runbook are deferred to #192. The
[checked-in application configuration](../../agent-service/src/main/resources/application.yaml)
is the shared source exercised by bootstrap tests. It binds the HTTP server to
loopback on port 8081, exposes health only, and uses a separate bounded pool with
four connections by default and an allowed maximum of eight. Blocking database
health work runs away from reactive event-loop threads. Session HTTP routes require
the separate API opt-in and complete identity/grant configuration. No workflow
engine or worker launcher is installed. A model client is constructed when the
trusted model registry is enabled. Its dispatcher requires a separate opt-in.

Agent connection settings use the `SLICKFLOW_AGENT_DB_URL`,
`SLICKFLOW_AGENT_DB_USER` and `SLICKFLOW_AGENT_DB_PASSWORD` environment variables.
The JDBC URL's single `currentSchema` value selects the dedicated schema;
`agent` is the conventional name. Public, system, control-plane and Flowable
schema names are rejected. These settings are independent of the control-plane
connection settings. Credentials are supplied out of band and must not be committed.

An operator must separately provision a migration owner and an existing runtime
role in a disposable or explicitly approved target database. The explicit
migration entry point additionally requires `SLICKFLOW_AGENT_DB_RUNTIME_ROLE`
to name that runtime role. It owns schema creation and Flyway history, applies the agent's
own V1, and grants only agent-table access to the runtime role. The runtime role
must be distinct, nonprivileged and unable to assume the migration owner. Runtime
startup checks its privileges and validates existing migration history; it never
creates, repairs or migrates schemas. Runtime cannot update events, profiles or
receipts, delete agent rows or create/alter agent schema objects. Mutable state has
identity-preserving triggers. Database-wide temporary-table grants are not changed;
constraint functions resolve their own schema explicitly so temporary tables cannot
shadow their validation data.
The bootstrap tests exercise the migration entry point and startup with separate
roles; this is not a production provisioning recipe.

Context snapshot metadata is append-only for the runtime role. PostgreSQL checks
that both event range endpoints exist in the session, that the artifact belongs
to the same project, and that the summarizer profile revision exists. The source
manifest is a JSON object limited to 256 KiB in PostgreSQL text form. Compaction
and reconstruction are pending.

The artifact metadata table uses a project ID and opaque artifact UUID. The
runtime can insert and read metadata, and the database validates the digest
format and byte size. Immutable run workspace pins use same-project foreign keys.
The [artifact guide](agent-artifacts.md) describes byte verification, local
promotion, orphan cleanup and restore operations.

The released control-plane V1, its Flyway history, schema search path and runtime
credentials stay independent. Agent V1 evolves directly before the first agent
release; upgrading an existing development agent schema requires recreating that
disposable fixture. Never repair or replay the released control-plane migration
to install the agent. Database-wide public grants, shared role memberships and
capacity remain operator responsibilities; startup rejects privileges that violate
the checked agent isolation contract. The automated cross-schema check recognizes
the standard `slickflow` and `flowable` names; an operator must also inspect any
custom schema names and shared memberships before approving a target database.

## Durable internal operations and limits

The framework-free `AgentSessions` input port is wired to imperative JDBC
transactions. It creates sessions, inserts immutable profile revisions, reads
bounded event pages, submits queued runs, and records checkpoints. These are
trusted internal storage operations, not remote authorization or model
qualification. Profile installation here stores bounded nonsecret metadata;
#183's [model guide](agent-model-profiles.md) owns the trusted registry, qualification
and compatibility checks. The caller must supply
a canonical request digest to submission; #184's [API guide](agent-api.md) owns authenticated request decoding, server
digest construction, expected versions and application project/resource authority.

Submission checks the stored project and owner identity, locks the session row,
allocates its next event sequence, and commits a queued run, input event, receipt
and outbox entry together. Repeating the same scoped key and digest returns the
original run/input identity; conflicting content or another live run conflicts.
Receipts are retained without expiry in this foundation, because retention and
retry horizons remain unresolved. A checkpoint locks the same session and run,
requires its expected version and a nonterminal current state, then commits an
event, checkpoint/version update and outbox entry. Failed transactions consume
no sequence. Events are ordered by their committed session sequence; pages are
limited to 100 rows. The initial versioned payload format is a bounded string map,
not arbitrary model output, file content or a secret store.

The dispatch port locks the admission row before the session and run and checks
the database lease, owner, fence and expected version before writing. The
unfenced checkpoint port refuses writes to admitted runs. No network or model
call occurs while a storage transaction holds locks. Outbox publication, artifact
retention and verified recovery remain separate work.
