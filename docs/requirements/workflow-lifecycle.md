# Repository workflow lifecycle v1

This proposed contract defines how repositories publish immutable workflow
versions and separately select the version eligible for future starts. It covers
ownership, source validation, authorization, lifecycle state and retention.
Registration describes a process; activation makes a version eligible. Neither
operation executes it.

**Implementation status:** these lifecycle operations are not yet implemented.
The deployed service provides authenticated webhook receipt/classification with
execution disabled. The [consumer guide](../user-guide/project-workflows.md)
explains the concepts and interactions; the [roadmap](roadmap.md#goal-2--workflow-registration-and-unregistration)
tracks implementation and acceptance separately from this specification.

## Portability boundary

Lifecycle behavior is independent of the control-plane host operating system and
CPU architecture. Consumers use the authenticated HTTP contract and repository
source; registration and activation require no particular client OS, shell, JVM,
Docker installation or access to the control-plane filesystem. Repository bundle
paths use `/` as their canonical separator for validation and digest calculation;
they are repository-relative identifiers, not host mount paths. Clients must
preserve committed bytes rather than applying local line-ending conversions.

A project's future activity performers may need project-specific tools or a
particular execution platform. Those requirements belong to the activity's
capability contract, not lifecycle enrollment, registration or activation. Lifecycle
management does not provision performers. Control-plane packaging, supported host platforms,
container/kernel requirements and operational setup belong in the
[deployment/operator guide](../user-guide/control-plane-hosting.md), not this
consumer contract.

## Ownership and authority

A configured integration and immutable external repository ID identify a
repository; its display name/default branch can change without changing ownership.
A repository owns multiple workflows, each with a stable internal UUID and a
repository-local key. Keys use lowercase letters, digits and hyphens, start with
a letter and contain at most 63 characters. Names/URLs are descriptive, never
credentials. A workflow is not tied to an Epic, story, language or GitHub App.

Lifecycle requests use short-lived OAuth2 access JWTs from the configured external
issuer, with the configured SlickFlow audience and expiry. Existing worker scope
and webhook signature validation do not grant lifecycle authority. GitHub Actions
may obtain a lifecycle credential through the configured issuer's federation;
SlickFlow does not issue credentials or accept an arbitrary GitHub ID token as a
lifecycle access token. Enrollment must establish and verify the actual issuer,
caller grants and repository source access before a project can use the API.

Trusted server configuration maps issuer/subject to repository grants. Four
permissions are distinct: `slickflow.lifecycle.repositories.manage`,
`slickflow.lifecycle.read`, `slickflow.lifecycle.register` and
`slickflow.lifecycle.activate`. Enrollment is an operator action; routine project changes use scoped
callers. Registration covers validation, version publication and retirement/
restoration; activation covers active-version replacement and deactivation.
A caller may hold both permissions but must invoke the operations separately.
Client-supplied repository IDs, workflow files and token scope alone cannot create
a repository grant. Denied requests disclose no inaccessible repository content.

## Repository bundle and provenance

V1 uses a YAML manifest and a supported BPMN 2.0 process, retained as one immutable
bundle. The fixed directory is `.slickflow/workflows/` followed by the workflow
key. It contains `workflow.yaml`, `process.bpmn` and explicitly listed UTF-8 JSON
schema files below `schemas/`. One bundle has one executable process definition;
it may describe external or human activities without implementing their performers.

A bundle has at most 32 files and 1 MiB total uncompressed bytes. The manifest is
at most 32 KiB; each other file at most 256 KiB; manifest collection nesting is
at most 16 levels. Duplicate keys, YAML aliases/custom tags, duplicate/undeclared
files, symlinks, submodules, archive extraction, absolute/traversing paths and
external/network resource references are rejected. These are initial supported
limits, not sustained-load claims. There are no floating includes or dependencies.

The server fetches each file at the explicit full Git commit from the enrolled
repository using scoped contents-read access. The commit must belong to its
configured trusted definition ref, initially the repository's default branch;
changing trusted refs is an enrollment change. The request never instructs the
server to run code, fetch arbitrary URLs or resolve mutable branch content as the
version. A registration from CI requests publication; the server corroborates
repository/source authority and exact bytes independently.

The manifest has the following logical fields. A formal validation schema and
tested serialized examples are not yet available; this field specification defines
the intended semantics rather than a ready-to-use configuration.

| Field | Contract |
|---|---|
| `formatVersion` | Integer 1; unsupported versions fail rather than falling back. |
| `workflowKey` | Matches the enclosing repository workflow directory. |
| `displayName`, `description` | Optional bounded text, not routing or authority. |
| `process` | The local `process.bpmn` resource. |
| `resources` | Exhaustive unique list of local schema resource paths. |
| `inputSchema`, `outputSchema` | Local JSON Schema references for the workflow's data contract. |
| `activities` | Unique BPMN node IDs, external/human kind, capability identity and explicit version, and local input/output schema references. |
| `branches` | Sequence-flow IDs mapped to the typed gateway predicates below; exclusive gateways require a default and parallel gateways have no predicates. |
| `starts` | Unique binding IDs and manual/event declarations, including their input schema and event predicate when applicable. |
| `continuations` | Unique IDs, declared event/result schemas and explicit instance/activity correlation fields, distinct from new-start bindings. |

Unknown top-level manifest fields are rejected. Collections and predicates are
bounded by the bundle limits; empty logical predicates and duplicate binding/node
IDs are invalid. Display name/description are limited to 128/1024 characters.
Optional human version labels are request metadata, not process routing fields.

JSON Schema uses the 2020-12 dialect with local references only; external refs and
custom executable validators are unsupported. Definition data includes no secret
values. Capability/credential references declare a typed contract, never grant
permission or name a Java class, shell executable or unrestricted endpoint. Bundle
validation checks their identity/version/schema only; no online capability catalog
or performer availability is required. Runtime resolution requires a separately
authorized execution service.

The bundle digest hashes a canonical JSON array of file descriptors sorted by
UTF-8 relative-path bytes. Each descriptor contains exactly `path`, `length` and
`sha256` in that key order: the repository-relative path, nonnegative byte length
and lowercase SHA-256 hex of the exact file bytes. The canonical encoding is:

- Array/object delimiters, colons and commas are literal ASCII, without whitespace,
  a byte-order mark or a terminal newline.
- Integers use ASCII decimal digits with no sign, exponent or leading zero except
  the value zero itself.
- Strings use double-quote delimiters. Escape a quote as backslash followed by
  quote and a backslash as two backslashes. Encode each control character U+0000
  through U+001F as backslash, lowercase `u`, and its four lowercase hexadecimal
  digits; short escape forms are never used. Do not escape `/` or any other
  character. Encode all remaining Unicode scalar values directly as UTF-8, with
  no Unicode normalization. Invalid Unicode and unpaired surrogates are rejected.

SHA-256 of those exact array bytes is the bundle digest. These rules select one
encoding rather than a serializer's default JSON output. Preserve original file
bytes; changing whitespace or any resource changes the digest. Source commit/path
and repository identity are recorded separately, not trusted because they appear
in a manifest.

## Supported process and declaration subset

V1 supports one process with unique node/flow IDs, a none start, none ends,
sequence flows, receive tasks bound to declared activities, exclusive gateways
with a default branch, and paired parallel split/join gateways. All nodes must be
reachable from the start and able to reach an end. The sequence-flow graph must
be acyclic: validation rejects every directed cycle, including a self-loop, even
when a predicate appears to limit traversal. BPMN standard-loop and multi-instance
activity characteristics are also unsupported. V1 defines no retry counter or
loop-bound declaration. A finite remediation sequence must use distinct activity
nodes and forward branches within the bundle limits; reusable retry loops require
a separately reviewed extension. Validation checks these structural constraints
and graph/resource consistency; it does not guarantee completion of external or
human activities or correctness of future runtime side effects.

Receive tasks represent externally performed work or human decisions; they do not
implement an executor. No repository-supplied script, Java delegate, class name,
listener, expression language, timer start/job, event subscription deployment,
subprocess/call activity or engine extension is accepted. XML DTDs and external
entities are forbidden. Registration must not create instances, timer jobs or
external effects. Engine integration tests must verify these absence-of-execution
invariants, including after failed or duplicate registration.

Branch predicates are typed declarations over named workflow/activity inputs or
results: equality, membership, existence, conjunction and disjunction. They are
not repository-authored engine expressions or JavaScript. V1 accepts scalar
literals and declared field paths only; no functions, arithmetic or dynamic code.
The trusted adapter can translate the validated process/predicate model for
Flowable; preserve the original bundle and the deterministic deployment artifact
identity. Arbitrary BPMN is not a supported upload interface.

Start bindings declare manual, event, or both through separate binding entries.
V1 event declarations identify GitHub event kind/action, a predicate and required
data fields. Event kinds are issues, pull requests, pull-request reviews, check
runs and check suites. Allowed normalized predicate fields are action, issue
number, pull-request number, ref and label name; repository/integration scope is
fixed by enrollment, not chosen by a predicate. Equality/membership/existence and
bounded conjunction/disjunction use the same non-executable predicate grammar.
Every referenced field has a declared type; missing/unknown fields or operators
are validation errors. Execution must implement the corresponding normalized
event data contract before enabling these declarations; today's minimal inbox
metadata is not assumed sufficient.

A continuation declares the required instance identity and expected activity/
result or work-reference correlation fields. Registration validates schema paths
and types, but does not resolve an instance, call an endpoint or consume an event.
Delivery identity and business correlation are distinct. No instance authority or
approval can be manufactured from an incoming label or activity result. A human
approval wait requires independently authenticated human evidence during execution.

## Performer and model declarations

A declared development capability is reusable across repositories and independently
swappable agent implementations and inference backends. Project-owned typed
activity data may express authorized agent, inference and model/profile selections
when its contract permits them; model-free services and human activities remain
valid. These are logical selection responsibilities, not new universal manifest
fields or a serialized executor protocol. Selection refers to trusted bindings,
not provider-specific endpoints, executables or credentials. The supported
schema/resource rules still govern validation.

Registration validates these declarations and retains their exact versioned
content. It does not instantiate an agent, contact or qualify an inference engine,
read publication credentials or require a model/executor to be available. Execution
later resolves compatible authorized implementations and records their concrete
identities per run. Lifecycle validation must not bind the project to a particular
agent product, engine protocol or per-project client. No agent deployment or
execution milestone becomes a prerequisite for lifecycle acceptance.
See the [performer boundary](../architecture/workflow-boundaries.md#reusable-performers-and-model-selection).

## Identity and immutable registration

The server assigns an opaque UUID to a version and records the repository,
workflow, source commit/directory, bundle digest, exact retained content/resources,
registration actor/time and exact engine process-definition ID. Engine lookup for
an instance will use that ID, never a mutable latest-by-key query.

The tuple of workflow, source commit and bundle digest is idempotent: an identical
registration returns the existing version. The same content at a different source
commit creates a distinct provenance version. Optional human version labels are
unique within the workflow and immutable once bound; reuse for another version
is a conflict. Version labels do not imply semantic compatibility or replace IDs.
The first registration creates a registered workflow with no active selection.
An existing retired workflow must be explicitly restored before another version
can be registered. A registration does not activate the version. A new version does not
change the active version. Concurrent duplicates cannot leave extra engine or
application registrations; failure rolls back the shared transaction.

## Lifecycle operations and concurrency

The public interface is a versioned lifecycle HTTP API. Its proposed operations
are specified below; tested invocations and client instructions are not yet
available. A client/CI helper consumes this API without depending on internal
classes. V1 does not require a UI or a general SDK.

| Operation | Required behavior |
|---|---|
| Enroll/inspect repository | Operator establishes trusted identity/ref/grants; authorized callers inspect their own enrollment. |
| Validate bundle | Read authorized pinned source and return bounded diagnostics/digest; persist no workflow or engine deployment. |
| Register version | Create/return a retained inactive version; an unregistered workflow requires explicit restoration first. |
| List/inspect | Show stable ownership, source/content/version/engine identity, registration and active state, including retained retired versions when requested. |
| Activate/replace | Select an existing version of the registered workflow, atomically replacing at most one active pointer; starts nothing. |
| Deactivate | Clear future-start eligibility while leaving registration and all version resources intact. |
| Unregister | Atomically retire the workflow and clear activation; retain versions, engine IDs/resources and history. |
| Restore registration | Explicit registration-authorized operation restores eligibility for later activation; it does not reactivate the old selection. |

The base is `/api/lifecycle/v1`. Resources are repository UUIDs and workflow
keys within their repository. The following are interface specifications, not
implemented endpoints or example invocations.

| Method and resource relative to the base | Operation |
|---|---|
| POST /repositories | Operator enrollment. |
| GET /repositories/{repositoryId} | Inspect authorized enrollment. |
| POST /repositories/{repositoryId}/validations | Validate explicit source commit/directory. |
| POST /repositories/{repositoryId}/workflows/{key}/versions | Register explicit source; return version identity. |
| GET /repositories/{repositoryId}/workflows | List registered workflows; include retired versions/state only on explicit authorized request. |
| GET /repositories/{repositoryId}/workflows/{key} | Inspect registration, active selection and lifecycle revision. |
| GET /repositories/{repositoryId}/workflows/{key}/versions | List retained version identities. |
| GET /repositories/{repositoryId}/workflows/{key}/versions/{versionId} | Inspect retained version/content/provenance. |
| POST /repositories/{repositoryId}/workflows/{key}/activate | Select version with expected revision. |
| POST /repositories/{repositoryId}/workflows/{key}/deactivate | Clear active selection with expected revision. |
| POST /repositories/{repositoryId}/workflows/{key}/unregister | Retire with expected revision. |
| POST /repositories/{repositoryId}/workflows/{key}/restore | Restore registration with expected revision. |

Mutation request data includes a UUID `requestId`; state-changing lifecycle commands
also include nonnegative integer `expectedRevision`. Register/validate identify
full `sourceCommit` and `sourceDirectory`; activate identifies retained `versionId`.
Successful responses identify the operation outcome, repository/workflow/version
as applicable, source/content/engine identity, registration/active state and current
revision; no secret material is returned. Register returns 201 for a new version
and 200 for a duplicate; validate/read/lifecycle outcomes return 200. Routine
client or CI use requires no source-writing permission from SlickFlow.

Each lifecycle mutation includes a caller-scoped idempotency request ID. Replaying
the same request/body returns its recorded outcome; reuse with changed content
is a conflict. Activation, deactivation, retirement and restoration require the
expected current lifecycle revision, incremented by accepted state changes.
Replays are recognized before comparing the now-advanced revision. Concurrent
conflicting requests cannot both succeed; no-op requests report unchanged state
without inventing a new activation. Retrying transport failures is safe with the
same request identity. Revoked or currently unauthorized callers cannot retrieve
a cached successful result as an authorization bypass.

Validation/unsupported content, unauthenticated, forbidden, absent, conflict,
size-limit and temporarily unavailable outcomes are distinct and actionable.
Use the HTTP contract's corresponding 422, 401, 403, 404, 409, 413 and 503 outcomes;
malformed request syntax is 400. Do not expose private source or credentials in
errors. Reads and failed requests create no lifecycle revision. Accepted results
identify durable state, not merely a queued publication request.

## Version retention and execution boundary

The workflow is registered or unregistered, independently of an active selection.
A registered workflow has zero or one active version. All retained versions stay
immutable and inspectable under authorization; v1 offers no physical version,
resource or engine-history deletion. An empty operational registry means zero
registered workflows. A registered but inactive workflow still exists; retained
versions of unregistered workflows do not make the operational registry nonempty.

A lifecycle change never rewrites an immutable reference target. Retention can
be verified independently of a working executor using reference fixtures and
contract tests. Future execution gives each independent invocation a version ID,
work context and engine-instance ID, retaining completed history. Multiple instances
may reference one version; no definition/version singleton constraint is allowed.
Deactivation/unregistration prevents future starts but must not break existing
continuation contracts. Exact execution and continuation interfaces remain future
work; they are not lifecycle endpoints.

## Chosen scope and tradeoffs

This v1 proposal chooses BPMN plus YAML over a new workflow programming language;
server-fetched immutable repository bundles over arbitrary uploads; a public API
and thin project CI/client over polling all repositories; one active version over
branch/environment activation selectors; explicit optimistic conflicts over last
writer wins; and retained versions over garbage collection. These choices keep
lifecycle management independently usable. Larger formats, subworkflows, scheduled starts,
new providers, dynamic capability discovery, execution, cancellation/migration and
physical purge require separately reviewed extensions.

The [architecture boundary](../architecture/workflow-lifecycle.md) explains ports,
transactions and engine isolation. The consumer guide explains how a project uses
these proposed behaviors. Neither document claims an implemented API, completed
onboarding or operational execution capability.
