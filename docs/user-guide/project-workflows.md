# Project-owned workflows — proposed consumer journey

**Planning guide for #129; these lifecycle operations are not yet implemented.**
This page contains no runnable commands or serialized workflow examples. Do not
attempt production setup from it. #166 supplies the tested definition example;
#168/#171 supply exact supported API/client instructions as those behaviors exist.
The [v1 requirements](../requirements/workflow-lifecycle.md) are the proposed
normative contract; [architecture](../architecture/workflow-lifecycle.md) describes
the implementation boundaries. Existing webhook receipt alone starts no workflow.

## Platform-independent use

Your project uses the lifecycle HTTP API and its own committed workflow bundle.
It does not need the control plane's operating system, CPU architecture, Java
runtime, Docker installation or host access. The workflow directory and resource
paths are repository-relative identifiers with `/` separators, not directories
to mount on a SlickFlow host. Preserve the committed bytes when preparing source;
local line-ending conversions must not change the registered content.

Project-specific execution tools and platform needs belong to activity capability
contracts when execution is introduced in #130. They do not restrict which
platform can author or manage a workflow. Operators maintain the service using
the separate [hosting guide](control-plane-hosting.md); its host prerequisites
are not consumer prerequisites.

## Prerequisites and responsibilities

A platform operator enrolls the repository/integration identity, trusted definition
ref and scoped issuer/subject grants once. The repository needs an initial commit
and readable definition source. Contents-read access for the platform and lifecycle
credentials for the consuming caller are different requirements. A working local
GitHub CLI does not prove either lifecycle grant or the platform's source access.
Secrets stay in the configured external secret store/issuer, not workflow files.

The repository maintainer owns definition changes and normal lifecycle requests.
Registration and activation permissions are separate; the same authorized caller
may possess both. The guide must state how a project obtains those scoped access
capabilities without hidden administrator commands for each workflow update.

Select the independent project early, confirm its ownership/access and record any
missing initial branch, source-read or authentication capability before building
against it. Its identity/evidence may stay private. No operator or source change
is claimed by this planning story.

## How your project engages SlickFlow

This sequence is proposed #129 behavior. The operator enrolls the repository and
caller grants first; the maintainer then uses an authorized manual client or
project CI for routine changes. No administrator handoff is needed for each
version. Every SlickFlow request below requires the caller's scoped access token;
validation/registration also require SlickFlow's separate source-read access.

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

An HTTP response confirms only its lifecycle operation. To inspect, deactivate,
unregister or restore, the project uses the same authenticated API boundary; no
host access or direct database updates are involved. Requests can fail validation,
authorization or revision checks; the journey below specifies those outcomes and
safe retries. The architecture guide separately diagrams
[current webhook receipt and future execution](../architecture/workflow-lifecycle.md#invocation-paths-and-execution-boundary).

## Lifecycle journey and expected observations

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

Do not describe an HTTP acknowledgement, registered version, active selection and
completed workflow instance as equivalent results. Execution starts and callbacks
are #130 behavior; #129 activation does not execute pending webhooks or checks.

A concurrent lifecycle update can make the expected revision stale. Read current
state and reconcile the conflict; do not overwrite another accepted decision by
blind retries. After a lost response, retry the same request ID/body. New content
with the same request identity or human version label is a conflict.

## Two consumers, one contract

SlickFlow authors its own development definition as an additional static consumer.
Its declared stages cover approved work, branch/workspace isolation, checks, PR
publication, bounded remediation, human review/merge waits and approved-queue
progression. Those declarations grant no execution or merge authority. Keep this
workflow independent of the external consumer's own definition and toolchain.

The separate project must author/validate/register/inspect/activate, replace and
retire/restore its workflow using the supported guide/client. No SlickFlow source
edit, private SQL insert, internal class import or undocumented setup is an
acceptable adoption workaround. Record guide, platform, example and project
revisions and fix missing instructions before claiming adoption.

## Behavior-to-verification map

This is the acceptance plan, not a report of completed tests. Each implementing
story must update current-status documentation and exact-example tests together.

| Promise | Required evidence | Owner |
|---|---|---|
| Repository ownership and scoped operations | Two-repository identity/isolation tests; actual issuer/source access preflight. | #165 |
| Supported reproducible bundle and clear errors | Exact shared-source valid/invalid examples, bounds/digest/resource/declaration validation. | #166 |
| Immutable inactive registration | Database/Flowable atomicity, duplicate/conflict tests, retained content and restart; zero execution effects. | #167 |
| Public registration and inspection | Authenticated API integration checks using the actual consumer interface. | #168 |
| Separate activation/replacement | Revision/replay/concurrency, restart and unchanged-reference fixtures; zero process/job effects. | #169 |
| Retirement/restoration and empty healthy registry | Public lifecycle tests, retained versions/history, restart and last-workflow retirement. | #170 |
| Instructions match behavior | Every exact snippet/shared source tested; full supported lifecycle journey; troubleshooting/permissions documented. | #171 |
| Usable released service | Exact main-built release and compatible deployment/health/receipt evidence; execution remains disabled. | #172 |
| Another project can adopt it | Independent repository follows the published guide; fix all undocumented gaps and retain sanitized results. | #173 |
| Real starts/concurrency/versioned callbacks | Real performer execution and instances using their pinned versions. | #130, only after #129 closes |

## Troubleshooting boundaries

An unavailable repository source, missing trusted ref, inaccessible issuer or
missing lifecycle grant is an onboarding capability gap. Report the exact missing
capability; do not edit database rows, copy a platform credential or substitute a
worker token. Invalid content must identify its supported contract failure.
Conflicts require lifecycle reconciliation; transient provider/storage failures
must not be reported as accepted publication. Required data unavailable for a
future start/callback is not repaired by guessing an instance or using a newer
version. Actual endpoint/status diagnostics arrive with implementation.

No registration/activation API, scoped publication credential delivery, independent
adoption, executor or development autopilot is claimed by this proposed journey.
