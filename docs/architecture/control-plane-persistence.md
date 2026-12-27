# Control-plane persistence bootstrap

Tracks [#7](https://github.com/skizzay/slickflow/issues/7), parent
[Foundation #1](https://github.com/skizzay/slickflow/issues/1). Consumes the accepted
[#18 research decision](https://github.com/skizzay/slickflow/issues/18); no POC code
is adopted. [Documentation PR #26](https://github.com/skizzay/slickflow/pull/26)
publishes the separate research record and category layout.

The proposed [workflow lifecycle boundary](workflow-lifecycle.md) defines #129's
new repository/version/activation persistence and shared inert-registration
transactions. It is not implemented by the current bootstrap schema or this
contract story; existing retained evidence must be preserved on adoption.

## Workflow-free startup

After explicit migration, the default runtime validates the database schemas and
can initialize Flowable with zero workflow definitions
([#134](https://github.com/skizzay/slickflow/issues/134)). With execution disabled,
startup and restart leave workflow and activity registrations, deployed Flowable
definitions and persisted history as stored. A fresh database has zero registrations,
deployments, executable definitions, runs, jobs or dispatch checkpoints.
Optional [webhook ingress](webhook-inbox.md) can still receive and classify signed
deliveries.

The PostgreSQL integration tests check application registration and Flowable
deployment and definition counts independently. They also check HTTP health and
signed receipt/classification across restart, and preservation of retained
registrations, definitions, a waiting run and its engine history. Verify inventory
separately from health on an existing database. The
[hosted inventory](../user-guide/control-plane-hosting.md#read-only-workflow-inventory)
reads registrations, engine definitions, runtime instances and retained history
from both schemas in one read-only snapshot.

## One-time bootstrap removal

[#138](https://github.com/skizzay/slickflow/issues/138) supplies an explicit
standalone maintenance mode for the owner-reviewed removal of the unused
bootstrap v1 registration and its sole Flowable definition, deployment and BPMN
resource. The operator supplies the exact version 1 plan as a private pinned
file. The plan identifies the dedicated database and both schemas, PostgreSQL
version, Flyway V1 checksum and Flowable schema version, and the exact definition,
deployment, resource and resource SHA-256. The application constrains the
workflow key, version, deployment name and resource name to the bootstrap
contract. The operator uses the [existing broker](../user-guide/control-plane-hosting.md#preserving-transition-to-a-workflow-free-service)
for approval, closed ingress, serialization and old-runtime fencing.

`BootstrapRemoval` defines the framework-free transition and transaction
contracts. The JDBC adapter reads the fixed V1 and Flowable 8 inventories and
checks the exact identities, empty dependent-work tables and expected schema
versions. Custom tables and views, inherited or RLS tables, user triggers,
rules and incoming foreign keys from outside the dedicated schemas block this
bounded operation. Inspection uses read-only repeatable read and starts no engine.
The fingerprint covers retained application and engine rows and catalog ownership
and grants in the dedicated schemas. The broker retains the original fingerprint
and checks compatibility and host state independently.

Removal requires a matching original fingerprint after acquiring table write
locks. It calls Flowable's non-cascading deployment removal and deletes the exact
domain registration with the same JDBC transaction manager. It checks the
expected target inventory and preserved rows and grants before commit. A failure
rolls back both stores. A read-only target snapshot is evidence for broker
reconciliation and never authorizes a second mutation. The standalone mode
applies no migrations, schema repair or grant changes and has no HTTP entry point.

## Selected stack

Java 21, Spring Boot 4.0.9, Flowable OSS 8.0.0, PostgreSQL 17.11. Maven 3.9.9 is
provided by the development build container. Boot manages JDBC, Flyway and test
dependency versions. This advances the research stack deliberately: Flowable 8
requires Spring Framework 7 / Boot 4 and defaults to Jackson 3. Boot 4.0.9 is the
current patch in that compatible minor line; Boot 4.1 is not needed for this
bootstrap. PostgreSQL remains on the research major with current maintenance fixes.
Compatibility is tested here; these pins do not establish Pi capacity, legal
clearance or a complete security/deployment review. Re-evaluate patches before deployment.

The development PostgreSQL default remains 17.11. The #110 packaging work also
verifies all 90 existing tests and full Maven verify/package against disposable
PostgreSQL 18.6 on amd64. Packaged migration/replay and DML-only runtime health
pass on 18.6. See [packaging verification](../user-guide/control-plane-packaging.md)
for reproduction and ARM64/production-connectivity limits.

Sources checked for this implementation:
[Flowable 8 release](https://github.com/flowable/flowable-engine/releases/tag/flowable-8.0.0),
[Boot 4.0 requirements](https://docs.spring.io/spring-boot/4.0/system-requirements.html),
[PostgreSQL maintenance policy](https://www.postgresql.org/support/versioning/).

## Ownership and transactions

One modular Spring Boot control plane uses one datasource and one Spring Boot auto-configured JDBC
transaction manager. `slickflow` contains Flyway-managed domain tables, registry
metadata, pinned run identity, dispatch skeleton and webhook delivery metadata.
`flowable` contains engine-managed tables. The domain schema comes solely from
pgJDBC `currentSchema` in `SLICKFLOW_DB_URL`, for example
`jdbc:postgresql://db:5432/slickflow?currentSchema=slickflow`. The separate engine
schema remains configurable with `SLICKFLOW_ENGINE_SCHEMA` / runtime YAML
`slickflow.database.engine-schema` (default `flowable`). Both are validated,
distinct dedicated lowercase identifiers; missing/multiple/current-public/system
schemas are rejected. The driver initializes every physical connection's search
path, equally for Hikari runtime connections and the standalone migrator.
At pool initialization, Hikari's default schema is also derived from that URI so
it restores the domain schema when Flowable temporarily changes a borrowed
connection's schema. This is not another user-configurable domain-schema setting.
Flowable 8 also changes schema on every command when its session factory has an
explicit schema. After startup validates the engine schema, runtime clears that
session-factory override while retaining qualified engine table SQL and engine
schema metadata. This prevents an engine call from changing the search path in
the shared domain transaction. Regression tests cover unqualified domain writes
alongside engine operations and pool borrowing. Recheck this Flowable integration
point on engine upgrades.
Flyway creates/manages the configured schemas and default schema explicitly;
domain migration SQL and registry queries use unqualified names. No SQL schema
placeholder or independent domain-schema setting remains. Changing the URI selects
a different schema; it does not rename or move existing data.
There are no cross-schema foreign keys
into engine internals; engine IDs are opaque correlation values. The registry
uses a composite foreign key so a run's key/version cannot name another engine definition.

A run is unique for its `(story_id, approval_id)` pair. PostgreSQL rejects a
second run even when its run and engine-instance IDs differ; a new approval ID
is a different identity. This is database protection, not an enqueue operation
or permission to retry work. The bootstrap PostgreSQL test verifies both cases.

Starting a workflow and storing its domain correlation must use the same Spring
transaction. A PostgreSQL-backed rollback test demonstrates both writes roll back
together. A version change requires a new registry version to preserve existing
registered definitions.

The bootstrap has no run-start endpoint, scheduler or worker claim/completion API.
The opt-in [manual approval command](manual-plan-approval.md) records one configured
human approval through existing lifecycle guards using a pre-existing workflow
registration. The restart test explicitly provisions a side-effect-free waiting
process and a clearly marked approval fixture, deploys a second definition, and verifies
the original run and stored plan/config/approval identity remain unchanged.
No job update implicitly marks a story merged. #14 owns guarded domain transitions;
#9/#15 own lease/fencing/recovery policy, and #8 owns verified inbox ingestion.
Schema states are a constrained initial vocabulary, not those completed behaviors.

## Execution intent persistence

The `execution` feature provides the framework-free `ExecutionRun` correlation
value and `ExecutionStore` outbound port, implemented by `JdbcExecutionStore`
(#95). Storage itself starts no Flowable process or parent lifecycle transition;
Spring composition wires it into the approved starter and initial-activity handler.

The adapter copies exact immutable manual-approval and registered-definition pins,
including the original approver and approval timestamp, into a run. Initial job
intent is bound to the run/process/definition tuple and a registered activity,
with the unique key `initial:<run UUID>`. Lookup returns only matching pins with
a complete initial-job correlation; conflicting or partial records fail closed.
Duplicate writes are command conflicts; other database failures are reported as
storage unavailable without exposing SQL through the port.

This storage port is not approval authority. Its caller must verify current
approval through `PrepareApprovedStory`, hold root-to-leaf parent locks and invoke
all writes inside the same outer transaction as engine startup. The adapter joins
the caller's transaction. The approved starter below supplies that boundary;
repository-specific workflow selection remains #93. PostgreSQL tests verify exact
stored pins, reload, mismatch rejection, uniqueness and rollback of run/job together, without claiming engine dispatch.

## Classified source delivery persistence

The execution feature's `ApprovedEventTarget` and `ApprovedEventInbox` port (#103)
provide the storage boundary for the #84 dispatcher. `JdbcApprovedEventInbox`
claims only processed, classified `issues/opened` deliveries matching the
server-selected local repository/story, repository external ID, installation ID,
issue ID and local story issue number. Other actions, mismatches and unclassified
or unprocessed deliveries are left untouched. Routing identity grants no approval.

Claims lock inbox rows in deterministic received-time/delivery-ID order with
`FOR UPDATE SKIP LOCKED`; competing consumers can claim different deliveries.
Partial indexes on the processed `issues` subset support both ordered selection
(`received_at, delivery_id` btree) and metadata containment (`jsonb_path_ops` GIN).
The planner chooses between ordering and selectivity according to data statistics;
these indexes do not guarantee constant-time claims over a large checkpointed
backlog. They add write/storage cost when deliveries become processed.
Both operations require an active caller transaction. The caller must keep claim,
approved startup and checkpoint in that same transaction; committing a claim alone
does not reserve a delivery. `workflow_source_delivery` binds a classified delivery
to a domain run, allowing multiple source deliveries for one run. Recording the
same binding is idempotent; a different run for that delivery fails closed. A
checkpoint excludes that delivery from subsequent claims, and rollback restores
pending work and removes uncommitted checkpoints. The caller remains responsible
for matching the selected run to the approved story; storage is not authorization.

PostgreSQL tests cover routing exclusions, processing/classification prerequisites,
checkpoint replay/conflict, caller rollback and competing claims. These sanitized
storage fixtures establish neither webhook authentication nor engine startup.
`ApprovedEventService` implements the framework-free `DispatchApprovedEvent` port.
It claims one delivery, calls `StartApprovedExecution` with the server-selected
`ManualPlan`, then checkpoints the returned run in one outer transaction. Nested
starter/preparation transactions join it; a checkpoint failure rolls back engine,
run, job and parent transitions as well. A second delivery for the same approved
story checkpoints the existing run; replay after restart creates no extra job.

Opt-in Spring composition shares the same configured `ManualPlan` bean with the
manual approval use case. The webhook supplies neither pins nor approver identity.
`ApprovedEventPoller` runs blocking work on Spring's scheduler, never a WebFlux
event loop, starting after one configured interval and processing at most 100
successful items per tick. The first failure stops the batch, logs only fixed text
and leaves the delivery pending. Missing/revoked approval is rechecked on each
attempt; no failure is caught inside the transaction. This intentionally supports
one configured story only: no cross-story fairness, retry budget, dead-lettering,
provider API calls, worker execution or later BPMN progression is added.

Signed-ingress use-case tests exercise real HMAC verification, JSON decoding,
classification, dispatch and Flowable/PostgreSQL persistence, including invalid
signatures, routing mismatches, approval deferral/revocation, duplicate delivery
IDs, new IDs for the same issue, restart and checkpoint-failure rollback. Operator
approval uses the existing explicit fixture actor; HTTP/JWT validation is covered
separately, not a live GitHub/IdP experiment. See the
[local setup](../user-guide/local-control-plane.md#optional-approved-event-dispatch)
for required switches and routing settings.

## Approved execution startup

`slickflow.execution.enabled` defaults to false. The optional legacy backend
exposes the trusted Java `StartApprovedExecution` port (#89) and requires a
pre-existing `approved-story` v1 registration. Startup validates the stored
content hash against the packaged v1 BPMN and checks that its referenced Flowable
definition exists. It also requires `develop-story` v1 with v1 input and output
contracts. Missing or incompatible entries fail legacy startup before the
starter or scheduler can run, with the registry left intact. Tests provision
these entries explicitly. This backend supports one workflow; repository-specific
selection remains #93.

`ApprovedExecutionService` joins `PrepareApprovedStory` inside one outer imperative
transaction, retaining root-to-leaf locks until commit. Preparation verifies current
and immutable approval and activates the matching parents through lifecycle guards.
An existing pinned run returns its stored correlation without another engine start.
Otherwise, an injected UUID supplier allocates run/process/job identities, the store
copies the approved pins, and the Flowable adapter starts that exact definition.

BPMN invokes `ApprovedActivityDelegate` through the engine's explicit bean allowlist.
The delegate calls `QueueInitialActivity`; `InitialActivityService` persists the
initial PENDING `develop-story` v1 job in the same transaction. BPMN then enters
`awaitOutcome`. Neither the starter nor worker transport is a Java activity router.
The core depends on lifecycle ports, never its adapters; Spring configuration wires
JDBC, transaction and Flowable implementations. Engine types stay in adapters.

```mermaid
flowchart LR
    Inbox[Classified issue opened] --> Poller[Opt-in scheduled dispatcher]
    Poller --> Caller[DispatchApprovedEvent]
    Caller --> Claim
    subgraph TX[One Spring transaction]
        Claim[Lock matching classified delivery] --> Prepare
        Prepare[Verify approval and prepare parents] --> Existing{Run exists?}
        Existing -->|Yes| Replay[Return stored correlation]
        Existing -->|No| Run[Persist pinned run]
        Run --> Engine[Start exact Flowable definition]
        Engine --> Queue[BPMN queues initial job]
        Queue --> Wait[Durable awaitOutcome]
        Wait --> Checkpoint[Checkpoint source delivery and run]
        Replay --> Checkpoint
    end
    TX --> Commit[Commit together or roll back together]
```

PostgreSQL tests verify concurrent starts yield one run/job/process, restart replay,
revoked/mismatched approval denial, and rollback of parent states, audit, run, job
and engine records during dispatch and after engine startup. Runtime remains opt-in
and has no start HTTP endpoint, worker execution or publication. The diagram shows
the inbox path; trusted direct Java startup does not claim/checkpoint a delivery.
Future WebFlux callers must execute the entire imperative operation off event-loop
threads. A returned correlation inside a larger transaction is acknowledged only
after its caller commits. Worker completion/progression remains separate work.

## Schema initialization

SlickFlow is developing its initial release. One V1 migration defines the current
domain schema, including verified webhook identity and guarded lifecycle state.
There is no supported upgrade path between development revisions. Initialize a
fresh disposable development database after changing V1; preserve any needed data
before recreating it. The application does not repair history or delete data.

Runtime uses Flowable schema-update `false` and Flyway validation only. Missing or
incompatible tables/checksums stop startup. The separate `-migrate.jar` executable
runs Flyway first, then Flowable schema maintenance and exits. It uses no Spring
application context, HTTP server or workflow registration. Run it before starting
runtime, using a migration identity with DDL privileges. Runtime needs schema
USAGE and table DML/sequence privileges, not DDL. Initialization must be serialized
across the entire Flyway-plus-engine command; those steps are not one transaction.
No automatic clean, baseline, repair or application-startup DDL is enabled.

The development Compose database uses a disposable local administrator. Do not
reuse that identity/password for deployment. Provision deployment roles separately;
the integration test also verifies runtime startup with a DML-only identity.
Supported release upgrades, blue-green coexistence and data conversion are outside
the initial-release contract.

## HTTP and deployment boundary

Runtime uses Spring WebFlux/Reactor Netty and reactive Spring Security, and binds
to loopback by default. JDBC/Flowable remain imperative/blocking and share Boot’s
JDBC transaction manager. Application-owned request persistence runs on bounded elastic threads; Actuator
adapts the JDBC health contributor for reactive execution. Future HTTP
handlers must delegate the whole imperative transaction to a bounded blocking
executor (for example `Mono.fromCallable(...).subscribeOn(Schedulers.boundedElastic())`),
never block a Netty event loop or span a JDBC transaction across reactive hops.
No R2DBC conversion is implied. Runtime binds to loopback by default. Only GET `/actuator/health` is public, with
status only; other routes are denied except explicitly enabled HMAC webhook ingress and the
OAuth2-protected manual approval routes. The optional [verified webhook ingress](webhook-inbox.md) is implemented in #8;
worker and other GitHub routes do not exist yet.
The local Docker command binds inside its container and publishes only host loopback.
No external identity service, tunnel or Docker host socket is configured. The
execution plane remains a separate Java controller and isolated job containers.

## Private hosting and recovery boundary

The [#111 hosting recipe](../user-guide/control-plane-hosting.md) supplies scoped
non-superuser migrator/runtime roles and a dedicated database on the existing
remote service. Bootstrap creates the database/roles only; the standalone migrator
creates and owns both schemas through Flyway, then applies runtime grants after
Flowable maintenance when `SLICKFLOW_DB_RUNTIME_ROLE` is configured. This optional
environment setting is an existing unprivileged PostgreSQL role identifier, not a
Spring YAML property. Without it, the migrator retains its schema/table maintenance
behavior and applies no deployment-role grants. Configured grants on existing
tables/sequences and defaults for future migration-owned objects are applied in
a repeatable transaction outside V1. Invalid roles or foreign schema ownership
fail closed. This does not make Flyway, engine DDL and grants one transaction. Runtime has no schema CREATE grant; migration
credentials remain separate. Database ACLs do not replace source/role/database HBA
restrictions, private listeners/firewalls or hostname-verified TLS. Backups cover
one database and preserve ACL/ownership metadata, not cluster roles or secrets.
Restore targets are new isolated databases, never automatic production resets.
Local restart/restore tests do not establish Pi startup or host-reboot durability.

## Hosted migration placement (#111)

The database admin agent runs the standalone migrator on the database server;
the Pi runs only the restricted runtime. Both artifacts must identify the same
approved source revision, using native images for their different architectures.
[Hosting](../user-guide/control-plane-hosting.md) owns the separate recipes,
LDAP/OpenBao credential delivery and cross-host maintenance coordination with
rotation. Runtime receives no migration secret. This placement preserves the
existing Flyway/Flowable/grant ordering and transaction boundaries.
