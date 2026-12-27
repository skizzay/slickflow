# SlickFlow Developer authoring

The Developer integration gives a trusted workstation process its own GitHub App
identity for story commits and pull requests. You remain the reviewer and manual
merger. This is a local authoring tool, not an autonomous agent, workflow executor,
public service or change to the running control plane.

## Availability and first-use sequence

The application code and tests are available in `developer-authoring`; live AppRole
enrollment and rule activation must be verified separately. The app is installed
only on `skizzay/slickflow`, with Contents and Pull requests read/write permissions.
It has no workflow-file write permission, administration permission or rule bypass.

Existing owner-authored PRs must be merged before requiring an independent review:
GitHub does not allow an author to approve their own PR. Integrate this authoring
change and the pending lifecycle documentation first. Then an owner activates the
two reviewed ruleset files and verifies their live readbacks. The initial review
rule covers Epic branches only; the update restriction covers both main and Epic
branches. Main retains its existing owner review/manual-merge policy until its
CODEOWNERS file has arrived through an approved integration. Authoring mutations
fail closed until the target branch contains the owner declaration and the live
rules require owner review and restrict integration-branch updates.

The original main protection/check policy stays in effect. These rulesets are an
additional layer, not a replacement or a change to release-verifier policy pins.
No production rollout or autonomous merge is authorized by setting up this tool.

## Credential flow

```mermaid
sequenceDiagram
    actor Owner
    participant Tool as Trusted workstation authoring tool
    participant Bao as OpenBao
    participant GitHub as GitHub App API
    Owner->>Bao: Once: enroll dedicated AppRole
    Note over Owner,Tool: Protect local RoleID and SecretID files
    Tool->>Bao: Authenticate with AppRole bootstrap
    Bao-->>Tool: Exact-policy session, at most 60 seconds
    Tool->>Bao: Read only Developer app record
    Tool->>Bao: Revoke OpenBao session
    Tool->>GitHub: Authenticate app with short-lived signed JWT
    Tool->>GitHub: Request single-repository installation token
    Tool->>GitHub: Verify identity, scope and owner rules
    Tool->>GitHub: Commit to existing story branch or open draft PR
    Tool->>GitHub: Revoke installation token
    Owner->>GitHub: Review changes and manually merge after checks
```

No token is printed, passed to a child process or written into Git configuration.
Each command authenticates afresh, so there is no manual token renewal and no
long-lived GitHub token cache. Installation tokens expire within about an hour
and are explicitly revoked at command completion, including when work fails.
If revocation cannot be confirmed, the command fails and the owner must reconcile
that token's expiry/provider state before retrying. A lost mutation response can
mean a commit or PR exists; inspect GitHub rather than retry blindly.

## Workstation setup

This operator tool currently requires a Java 21+ runtime and a workstation
filesystem supporting POSIX permissions. It is separate from the platform-neutral
workflow consumer contract. Build with the Maven `developer-authoring` profile, selecting the
`developer-authoring` module and its parent, with the `verify` goal. The default
reactor/container build excludes this workstation-only module; bootstrap CI
activates the profile so authoring tests still run on both native architectures. The executable artifact is
`developer-authoring/target/developer-authoring-0.1.0-SNAPSHOT.jar`.
The repository Bash launcher `scripts/slickflow-developer` invokes that artifact
when run through Bash;
`JAVA_HOME` may select the local JVM. It grants no access on its own.

Application settings use Spring properties in YAML. The application automatically
imports `~/.config/slickflow/developer-authoring/application.yaml`. Set
`slickflow.authoring.openbao-origin` there to the existing verified HTTPS origin.
The default bootstrap directory is that same private directory. Keep it owned by
the workstation user, nonsymlink and mode 0700. Its credential files must be 0600.
TLS uses the JVM trust store; do not disable certificate or hostname verification.
Do not store secret values in Spring settings or command arguments.

### One-time OpenBao enrollment

The app record already belongs at KV-v2 mount `secret`, path
`apps/slickflow/github-apps/developer`. It contains `app_id`, `client_id`,
`installation_id` and `private_key_pem`. Preserve all PEM lines. The integration
reads that record; it never creates, replaces or prints it.

Run the launcher from your own interactive terminal with Spring property
`slickflow.authoring.operation` set to `enroll`. It prompts for a short-lived
**non-root** administrator session, with input hidden. It refuses to overwrite
an existing dedicated policy, role or bootstrap files. It creates only the
`slickflow-developer-authoring` policy/role and a SecretID. It does not enable auth
mounts, change shared roles or retain the administrator token. Let the owner's
administrator session expire or revoke it after enrollment.

The dedicated policy permits only reading the exact app record and revoking its
own session. Issued service tokens have no default/identity policies and a maximum
60-second lifetime. Bootstrap RoleID, SecretID and the revocation accessor stay in
local protected files. The reusable SecretID has no expiry or use limit to support
automatic workstation login. It is a long-lived machine bootstrap credential,
not a short-lived token: restrict workstation access, rotate it after suspected
exposure, and revoke its accessor when retiring the workstation. This tool does
not claim automatic SecretID/private-key rotation or hardware-backed key custody.
Partial enrollment must be reconciled with OpenBao rather than overwriting state.

Run operation `check` after enrollment. It performs no GitHub write: it verifies
the app IDs, installation owner/status, repository selection, token permissions
and exact single-repository access, then confirms token revocation. A successful
authentication check alone does not mean that owner-review rules are active.

### Review and manual merge enforcement

The repository's `.github/CODEOWNERS` declares `skizzay` for every path. The proposed
`.github/developer-owner-review-ruleset.json` requires an owner approval, dismisses
stale approvals, requires approval after the latest push and resolves review
threads. It also blocks force updates and deletion. Initially it applies only to
`epic/*`, with no bypass actors. This enables App-authored stories as soon as the
authoring change reaches their Epic base. Extending it to `main` must wait until
CODEOWNERS reaches main and pending owner-authored main PRs have integrated;
otherwise the bootstrap can deadlock on self-approval or absent owner declarations.
Until then main keeps its existing manual owner approval/check policy, supplemented
by the new owner-only update restriction. The tool refuses authoring against main
until its full owner-review/declaration gate is ready.

The separate `.github/developer-owner-merge-ruleset.json` restricts updates to
those branches to repository administrators.
The current administrator inventory contains only `skizzay`. Recheck that inventory
when activating or changing collaborators: administrator membership expands this
exception. The app is not an administrator and cannot merge even after approval.
Administrators bypass only this update restriction, not the separate review
ruleset or the existing main checks. The tool itself exposes no merge API.

After existing owner-authored PRs have merged, create these exact rulesets through
GitHub's repository Rules settings or ruleset API using your owner identity.
Read back enforcement, targets and bypass actors; test with disposable integration
branches before relying on them. Do not grant the app bypass or administration
access to make an authoring failure disappear. The tool checks applicable rules,
owner declarations before every mutation. [GitHub hides bypass actors](https://docs.github.com/en/rest/repos/rules#get-a-repository-ruleset)
from callers without ruleset-write authority; this app deliberately has no such authority.
An owner-verified local `owner-rules.json` in the private bootstrap directory
contains the repository name and a `rulesets` object keyed by ruleset ID, whose
values are the complete owner-authenticated ruleset API readbacks including bypass
actors. Before using hidden bypass evidence, the tool compares the live ID,
revision timestamp (as an instant), enforcement, conditions, rules and source with
that snapshot. Missing evidence or any changed revision blocks authoring until
the owner identity re-verifies and records it. The snapshot is 0600 and contains
policy metadata, not credentials. GitHub remains the enforcement authority.

## Authoring operations

Select an operation with the Spring property `slickflow.authoring.operation`.
Operations other than `check` and `enroll` read an owner-prepared JSON request from
`slickflow.authoring.request-file`. No arbitrary provider URL or method is accepted.
Requests are limited to 1 MiB. These are field specifications, not runnable
examples or an execution protocol.

| Operation | Request fields and outcome |
|---|---|
| `commit` | `base`, `branch`, `expectedHeadOid`, `message`, `fileChanges`. Uses GitHub's atomic create-commit mutation with exact expected head; file additions contain repository path and base64 bytes, deletions contain path. |
| `pr` | `base`, `branch`, `title`, `body`. Creates a draft PR. Reconcile an existing PR before retrying. |
| `update-pr` | `base`, `branch`, `number`, `title`, `body`. Updates an open app-authored PR matching the branch/base. |
| `ready` | `base`, `branch`, `number`. Marks the draft ready, requests Copilot review and checks acceptance. If review is unavailable, report the failure and inspect the ready PR rather than claiming review succeeded. |

The planning/setup process creates the issue-linked story branch from its approved
Epic base before authoring begins. Native issue linkage uses GitHub issue authority;
it is not included in this app's Contents/PR-only permissions. The authoring tool
updates that existing branch and opens its PR rather than acquiring issue-write
permission merely to create a native link.

Bases are `main` or numeric `epic/` branches; authoring branches use the established
`feature/EPIC-STORY-description` shape and return to their approved base. Do not
use the app to bypass story dependencies, human plan approval or final Epic review.
There is no approval, merge, release, deployment or automatic issue-processing
operation. Making the app an author does not run code on its own or automatically
react to GitHub comments.

Copilot review availability is separate from App authoring permissions. A request
may return success without a visible requested reviewer. The tool checks GraphQL
review requests and reports an unconfirmed request as a failure even when the PR
is already ready. In that case the owner-authorized review-request process must
request/confirm Copilot using an eligible account; do not expand the App's
administrative permissions or claim that automated review has happened.

## Failure recovery and verification

Wrong file permissions, a revoked SecretID, sealed/unavailable OpenBao, invalid
PEM/IDs, expired tokens or missing rules fail closed. Provider bodies and credentials
are excluded from diagnostics. Fix bootstrap or provider access privately; never
paste the key, SecretID or token into a ticket. The app token is scoped to this
repository even if someone later broadens the installation.

Unit tests cover packaged Spring configuration, local file custody, token lifetime
and scope, session cleanup, JWT interoperability using disposable keys, provider
error redaction and absence of a merge interface. These do not substitute for
owner-local enrollment, a live authentication check, live ruleset readback or a
real app-authored PR reviewed and manually merged by the owner. Delivery status
and authorization evidence belong in the implementation issue/PR, not this guide.
