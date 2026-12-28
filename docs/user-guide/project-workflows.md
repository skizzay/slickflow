# Project-owned workflows

SlickFlow lets a project keep its workflow beside the code it governs. The project
owns the process, data schemas and activity requirements; SlickFlow manages
trusted registration, version history and the selection eligible for future runs.
A Java project can declare different activities from a C++ or Python project
without changing the control plane.

**Availability:** repository lifecycle operations described here are a proposed
design, not available endpoints. The deployed service currently receives and
classifies authenticated GitHub webhooks with workflow execution disabled. This
guide explains the intended system; it is not a production setup procedure.
Runnable API instructions and validated definition examples are not yet available.
See the [roadmap](../requirements/roadmap.md#goal-2--workflow-registration-and-unregistration)
for delivery status, the [lifecycle contract](../requirements/workflow-lifecycle.md)
for precise limits and API semantics, and the
[architecture guide](../architecture/workflow-lifecycle.md) for implementation boundaries.

## The concepts you work with

| Concept | Meaning |
|---|---|
| Repository enrollment | The operator establishes which repository SlickFlow may read, which definition ref is trusted and which callers may manage it. |
| Workflow | A named process owned by one repository, with a stable identity independent of branches and display names. A repository can own several workflows. |
| Definition bundle | The committed manifest, process diagram and local data schemas that describe the workflow. |
| Version | An immutable retained bundle with its exact repository commit, content digest and engine definition identity. |
| Registration | Makes a workflow and its retained versions available for lifecycle management. It does not choose an active version. |
| Activation | Selects one retained version as eligible for future starts. It does not start a run. |
| Instance | One invocation of a workflow. Future execution will pin each instance to its selected version so later edits cannot change an ongoing run. |
| Activity capability | A versioned description of work or a human decision required by the process. It is not an installed agent or permission to execute code. |

Registration and activation are separate so a project can publish and inspect a
new definition before making it eligible. Several instances may eventually use
the same version concurrently, such as work on different development branches.
The definition's trusted source ref and a run's development branch are different
concepts: branch work does not require overwriting the definition.

## What belongs in your repository

Each workflow has a directory under `.slickflow/workflows/` named for its workflow
key. Its `workflow.yaml` manifest identifies the process, local resources, typed
activity capabilities and declared starts/continuations. `process.bpmn` describes
the supported process graph. Local JSON schemas under `schemas/` define the data
exchanged by the workflow and its activities.

The supported process includes external or human activities, conditional branches
and parallel branches. It does not embed scripts, Java classes or secret values.
V1 rejects cycles and BPMN loop/multi-instance activity characteristics. Describe
a finite remediation sequence using distinct activity nodes and forward branches;
reusable retry loops are outside the supported subset.
A capability identifies the work needed; the future execution service must resolve
an authorized performer separately. A workflow therefore does not install an AI
agent, select a host or gain access merely by naming a tool.

SlickFlow reads the exact committed bundle itself. You request a source commit,
not a moving branch head or an arbitrary upload URL. The retained version records
both provenance (where the definition came from) and a digest (the exact bytes).
Editing or registering a new definition leaves older versions unchanged.

## Choosing a development performer

Your workflow describes the development task, project-specific steps and expected
results. Agent implementation, inference engine and model/profile are separate
selections resolved through trusted configuration. The agent carries out the task
and bounded tool loop; an inference adapter handles the chosen engine's model
requests. Compatible replacements use the same activity contract, without adding
product-specific commands or API formats to your workflow.

Where your activity's typed input permits selection, declare the authorized
agent/inference/model profile requirements in the committed contract. Different
combinations have different capabilities; an unsupported combination must report
that limitation rather than silently choose another. A selection does not provide
an arbitrary endpoint, executable or access permission.

Registration checks the supported declaration without launching an agent or
requiring an inference service. Actual binding, compatibility checks and run/result
handling belong to execution. Existing instances retain their versioned contract,
and active agent runs retain their resolved bindings when configuration changes.
Your project does not install a development application or receive provider keys
merely to register its workflow. Trusted tools handle later authorized repository
publication; human review and merge approval remain required.
See the [shared performer and tool boundary](../architecture/workflow-boundaries.md#reusable-performers-and-model-selection).

## Access and responsibilities

The operator enrolls the repository, trusted definition ref and repository-scoped
caller grants once. The repository needs an initial commit and readable definition
source. Two access paths are distinct: SlickFlow needs permission to read source;
your manual client or project CI needs a short-lived lifecycle access token from
the configured identity issuer. Local GitHub CLI access proves neither path.

Your maintainer owns definition changes and routine lifecycle requests. Read,
registration and activation permissions are distinct; a caller may hold more than
one. A registration credential cannot activate a version unless it also has that
grant. Routine updates use the public API, without operator handoffs, host login,
database edits or imports of SlickFlow's internal classes. Keep credentials in the
configured secret store/issuer, never in the bundle.

## Platform-independent use

The lifecycle HTTP contract requires no particular client operating system, CPU,
Java runtime or Docker installation. Repository resource paths use `/` separators;
they are identifiers in the repository, not control-plane mount paths. Preserve
committed bytes rather than changing line endings locally. Project-specific tools
and execution platforms belong to activity capability contracts. Operators use
the separate [hosting guide](control-plane-hosting.md) for service host requirements.

## From a committed definition to an active version

After enrollment, your manual client or project CI requests validation,
registration and activation. Each request is authenticated; SlickFlow independently
checks source and authority rather than trusting the caller's description of a
bundle. This sequence shows the successful path of the proposed design.

```mermaid
sequenceDiagram
    actor Maintainer as Project maintainer
    participant Repo as User project Git repository
    participant Client as Project CI or manual client
    participant CP as SlickFlow lifecycle API (proposed)
    participant DB as SlickFlow durable lifecycle state
    Note over Client,CP: Prerequisite: repository enrollment and scoped caller access
    Maintainer->>Repo: Commit workflow bundle
    Maintainer->>Client: Choose exact source commit and workflow
    Client->>CP: Validate pinned source
    CP->>Repo: Read exact committed bundle
    Repo-->>CP: Source bytes and provenance
    CP-->>Client: Diagnostics and bundle digest (no registration)
    Client->>CP: Register source with request identity
    CP->>Repo: Corroborate and validate exact source independently
    Repo-->>CP: Source bytes and provenance
    CP->>DB: Atomically retain immutable version and inert engine definition
    DB-->>CP: Retained version identity
    CP-->>Client: Version registered, inactive
    Client->>CP: Separately activate version with expected revision
    CP->>DB: Atomically select active version and record outcome
    CP-->>Client: Active selection and current revision
    Note over Client,DB: Activation creates no running workflow or dispatched work
    Maintainer->>Repo: Commit a later definition
    Note over Repo,DB: Register and explicitly activate again — old versions remain immutable
```

Validation reports whether the source fits the supported format without retaining
a version. Registration repeats the necessary source checks and retains an inactive
version atomically. Activation selects that version in a separate request. The
response identifies the resulting state, not merely an accepted background task.

| Step | Project action | Expected result |
|---|---|---|
| Onboard | Obtain scoped lifecycle access and inspect repository enrollment. | Stable repository identity and authorized capabilities; cross-repository access denied. |
| Author | Commit the manifest, supported process and local schema resources in the contracted workflow directory. | Project-owned immutable source candidate with no embedded credentials or external mutable dependency. |
| Validate | Ask for validation of that exact repository commit/directory. | Actionable diagnostics and digest, or clear rejection. No version, engine deployment, process or job is created. |
| Register | Publish the exact validated source through the supported API/client. | Retained version/engine identity and provenance, inactive. Repeating the same source/content returns the existing version. |
| Inspect | Read workflow, versions and activation state. | Exact version/source/content identities remain visible across restart. |
| Activate | Separately select the version using the expected lifecycle revision. | One active selection for future starts, no running instance or activity. |
| Update | Commit/register another version and explicitly replace the active selection. | The old immutable version/resources remain; only future-start eligibility changes. |
| Deactivate | Clear the active selection with the expected revision. | Workflow remains registered but has no active version. |
| Unregister | Retire the workflow through its lifecycle operation. | No registered/eligible workflow; retained versions/history remain inspectable. No automatic purge or cancellation. |
| Restore | Explicitly restore registration, then activate if desired. | Registration restored without silently restoring the old active pointer. |

## Updating a workflow without changing ongoing work

Suppose a project registers version A and activates it. A later commit produces
version B. Registering B leaves A active, giving the maintainer time to inspect B.
Explicitly activating B changes which version future starts may select; A and its
resources remain retained. Future instances already pinned to A will continue on
A, including after a restart. Their callbacks must identify the existing instance
and activity rather than resolve the latest definition.

Deactivation removes eligibility for new starts while keeping the workflow
registered. Unregistration retires the workflow and clears activation; it retains
version resources and history. Restoring registration does not silently reactivate
an old selection. Retiring the last workflow is a supported healthy empty registry,
not a reason to reset the database. Existing instance continuations must retain
their version references; execution and continuation interfaces remain future work.

## How events differ from lifecycle requests

Your project invokes the lifecycle API to manage definitions. GitHub independently
invokes the webhook endpoint when subscribed repository events occur. Today those
webhooks are authenticated, stored and classified; they do not register a workflow
or start one. Activation does not replay pending webhooks or run project checks.

The future execution design supports declared event-driven and manual starts.
A start creates a new independent instance using the eligible version. A
continuation supplies a result or event for an existing instance and its pinned
version. These are separate operations with different correlation and authorization
needs. Their exact interfaces are not yet implemented. See the
[invocation diagram](../architecture/workflow-lifecycle.md#invocation-paths-and-execution-boundary)
for the current and proposed paths.

## Recovering from unsuccessful requests

| Situation | What it means and what to do |
|---|---|
| Missing enrollment or access | Confirm repository identity, trusted ref, source-read access and caller grants with the operator. A worker token or webhook signature does not grant lifecycle access. |
| Invalid definition | Correct the reported format, graph, schema or resource error and commit the change. Do not bypass validation with direct database writes. |
| Stale lifecycle revision | Another request changed the workflow. Read current state and reconcile before deciding on a new request. |
| Lost response | Retry the same request ID and body to retrieve its recorded outcome safely. Reusing that ID with different content is a conflict. |
| Version-label conflict | The label already identifies another immutable version. Inspect it and choose a new label; do not repoint the old one. |
| Temporary source or storage failure | Retry with the same request identity when available. A failure is not evidence that publication succeeded; inspect durable state if uncertain. |

## SlickFlow as a consumer

SlickFlow's own development repository follows this same contract. Its planned
workflow describes work intake, isolated implementation, checks, PR publication,
finite feedback stages using distinct nodes, and human review/merge waits. Those declarations confer no
self-approval, merge or deployment authority. Another project can define its own
process and toolchain through the same interface, independently of SlickFlow's
own development workflow. Neither currently executes through the proposed lifecycle.
