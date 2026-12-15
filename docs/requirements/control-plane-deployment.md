# Initial control-plane deployment contract

Tracks [epic #108](https://github.com/skizzay/slickflow/issues/108) and
[target story #109](https://github.com/skizzay/slickflow/issues/109).
The owner selected the existing Pi, PostgreSQL service and Caddy, approved a
provisional runtime memory budget, and requested deployment. Memory-limit support
is verified. The admin reports completed LDAP/OpenBao account provisioning,
private database DNS/TLS and cross-host maintenance coordination. The admin reports
application initialization and runtime deployment completed in the supervised
backend; further configuration/ingress changes and remaining acceptance still
require reviewed policy and human approval. Backup is owner-deferred under #123.

## Baseline and integration

The initial source baseline is main commit
`0b364db6ea0aa0a13804186fd306e1d9f488ba18`. Its ancestry includes bootstrap
[PR #22](https://github.com/skizzay/slickflow/pull/22), merge `7fa6fa2`, and
verified inbox [PR #23](https://github.com/skizzay/slickflow/pull/23), merge `0e51840`.
Both merge commits were verified as ancestors of `epic/108` using Git.

`epic/108` starts at that baseline. Child branches use `feature/108-STORY`,
created from the latest epic head, and their PRs target `epic/108`.
The first branch is `feature/108-109`. No child dependency is satisfied until its
PR merges into this epic. Final integration into main requires human approval.
The request to start #108 authorizes this planning work; it does not approve
unknown target/access/cost decisions or authorize a live deployment.

## Target decision record

Record only sanitized facts here. Keep hostnames, private addresses, account
identifiers, access instructions and credentials in an owner-controlled private
inventory/secret store. Public evidence may say that access was verified without
publishing its sensitive details.

| Decision | Proposal | Approval / verification |
|---|---|---|
| Runtime host | Existing Raspberry Pi, Debian 13 / ARM64 | Authorized November 9 inspection reconfirmed OS/architecture and existing Forgejo; Pi model undocumented; admin reports native runtime startup and loopback health UP |
| Database host | Shared PostgreSQL 18.6 on separate Ubuntu Server 26.10 / x86-64 host | Owner-approved upgrade completed November 9; existing Authentik/Forgejo verified; Dedicated SlickFlow database/schemas and restricted LDAP logins verified by admin; admin reports application migration and ownership/runtime/default grants verified |
| Capacity | Provisional runtime budget of 1 GiB including a 512 MiB heap (`-Xmx512m`); no workers | Owner approved budget; Read-only verification now confirms Docker memory/swap limit support and an existing container limit matching its cgroup; SlickFlow peak usage remains unmeasured and active/saved boot flags differ |
| Persistence | Dedicated SlickFlow database on the selected remote PostgreSQL service | Admin reports private access restrictions verified; SlickFlow backup coverage and application persistence acceptance pending |
| Access | Existing administration plus restricted cross-host maintenance interface | Admin reports SlickFlow-specific TLS/LDAP/source restrictions and positive/negative tests passed |
| Packaging | Docker Compose runtime on Pi; reuse remote database | Pi Docker/Compose deployments previously verified; admin reports native runtime deployed; host-restart acceptance pending |
| Registry | Existing private Forgejo registry on the Pi with commit-linked immutable digests | SlickFlow OpenBao credential custody and operator PAT rotation verified. Registry readiness, including publisher and consumer access and capacity, remains under [#148](https://github.com/skizzay/slickflow/issues/148). The live exact-main credential exchange and first publication are verified under #139. |
| Ingress | Existing Cloudflare Tunnel public ingress; proposed route through Pi Caddy to runtime | Pi Caddy currently serves legacy loopback compatibility routes; SlickFlow public route, origin security, TLS ownership and rate limiting unprovisioned/unverified |
| DNS | Dedicated local SlickFlow service record resolves to Pi | Owner inventory only; this does not establish public DNS or ingress |
| Secrets | Existing OpenBao 2.7.2 available on database host | Admin reports SlickFlow policies, restricted machine access, separate consumer delivery and automated rotation/recovery verified |
| Deployment | Manual dispatch of an exact verified commit to an approved GitHub environment | control-plane-production requires owner review with admin bypass disabled; isolated per-attempt runner admission is manual |
| Cost | No new paid services without separate approval | Hosting, registry, storage/backup and network limits require confirmation |

Inventory sources: the [owner review on PR #116](https://github.com/skizzay/slickflow/pull/116#issuecomment-6754501694)
and subsequent owner-authorized operational inspection, PostgreSQL upgrade and
acceptance on November 9, 2026 (November 10 UTC). OpenBao verification dates to
November 2. Private hostnames, addresses, access details and recovery material
remain in the owner-controlled inventory; this record contains sanitized facts.
The infrastructure maintenance approval does not authorize SlickFlow provisioning
or deployment.

The deployment spans two hosts. The Pi's retained PostgreSQL 17 instance is for
retired-service data/rollback and is not the selected SlickFlow database. Shared
PostgreSQL memory/storage belong to the remote host, outside the Pi allocation.
Existing tenants must remain isolated; provision SlickFlow-specific database,
schemas, DDL/DML roles and source/HBA restrictions. Existing Forgejo TLS access
and successful database/files backup/isolated restore do not verify SlickFlow
connectivity or backup coverage. Recurring/off-site backup policy is outstanding.
The development/test default remains PostgreSQL 17.11. Under #110, all 90
SlickFlow tests and full Maven verify/package passed against disposable PostgreSQL
18.6 on amd64, plus packaged migration/replay and DML-only runtime health. This
verifies local compatibility, not production TLS/HBA authorization or ARM64
execution. Native ARM64 image smoke checks remain required before deployment.
Do not silently change test pins or the shared database version.

The owner reports roughly 3 GB freed on the Pi by retiring an existing service;
November 9 inspection found about 7.1 GiB available RAM and 98 GiB free storage
on the Pi, plus about 28 GiB available RAM and 77 GiB free storage on the database
host. These are dated availability snapshots; repeat them before deployment and
measure SlickFlow under representative load. The approved 1 GiB budget includes
heap and native overhead. Read-only verification now confirms memory-cgroup
availability, Docker memory/swap support and a matching existing container limit.
Active boot arguments still contain both disable/enable memory flags while the
saved configuration contains only enable; the administrator should reconcile
that discrepancy. `-Xmx512m` caps only heap. Caddy, the tunnel and OS have separate Pi
memory needs. Migration memory remains to be measured and budgeted for serialized
maintenance. Validate startup and representative webhook traffic before claiming
a measured requirement; zero Docker stats is not evidence of zero memory usage.

### Verified infrastructure upgrade and remaining operational work

The shared PostgreSQL service was upgraded from 16.15 to **18.6** using a new
volume after coordinated backups and quiescing existing application writes.
Exact restored table contents, application role password hashes, ownership and
ACLs matched the source. Existing database credentials, LDAP identities, tokens
and application secrets were preserved. Private publication, source/database/role
HBA restrictions and hostname-verified TLS remain in place; the certificate sync
was updated for PostgreSQL 18's versioned data directory and its timer is active.

Live acceptance covered Authentik core/worker/LDAP health, directory search, real
Pi Forgejo connections over verify-full TLS 1.3, existing package tokens,
package reads/publication/cleanup, and unchanged denial of unrelated Pi-to-database
SSH/HTTPS. The owner accepted browser sign-ins. Existing public package ingress
was reopened and verified through HTTPS with an existing scoped token.
A fresh coordinated PostgreSQL 18/files backup restored into isolated PostgreSQL,
Authentik and Forgejo copies; exact data, pg_amcheck, readiness, existing login/token
and package hashes passed. This evidence covers existing services only.

The original PostgreSQL 16 volume and final migration backups remain retained.
New writes make rollback a deliberate preservation/reconciliation decision.
Recurring/off-site backup scheduling and retention, a controlled real-host reboot
test, and eventual retirement of retained PostgreSQL 16 data remain separate
follow-ups. No deletion or host reboot was performed. These completed operations
do not provision SlickFlow, satisfy its backup/restore or connectivity gates, or
approve its deployment. Pi memory containment is now verified by the later read-only inspection;
active/saved boot argument differences remain for administrator reconciliation.

### SlickFlow-specific remaining gates

Reuse specifically the Pi Caddy, not the separate database-host Caddy used for
private Authentik/OpenBao HTTPS. Proposed ingress is Cloudflare Tunnel → Pi Caddy
→ runtime. Verify/select the exact public route and origin access/transport,
certificate ownership/renewal and rate-limit enforcement before exposure. Existing
Pi Caddy does not establish public TLS ownership. No second proxy is planned.
The admin manages OpenBao custody and restricted runtime credential delivery;
this does not expose controller or migration credentials to runtime.

Before actual provisioning/deployment, the owner must approve remaining operating
decisions and an authorized operator must recheck the target inventory. Record inspection date, sanitized
OS/architecture/RAM/free-storage facts, tool versions and pass/fail access results.
Do not infer target characteristics from the development machine. If access is
unavailable, retain explicit unverified status and keep dependent implementation
blocked. GitHub environment approval availability must be checked; if unavailable,
select an equivalent explicit human gate before implementing deployment.

## Bounded deployment requirements

Only the existing modular Spring Boot/Flowable runtime and a dedicated database
on the selected remote PostgreSQL 18.6 service are in scope. Reuse Pi Caddy
behind the existing Cloudflare Tunnel as the proposed ingress path;
a second proxy is not planned. Rate-limit enforcement must be verified before
public exposure. Enable signed webhook ingestion and asynchronous classification; expose
status-only health. Explicitly keep `slickflow.execution.enabled`,
`slickflow.execution.inbox.enabled`, `slickflow.manual-approval.enabled` and
`slickflow.worker.enabled` false. No worker, execution container, GitHub write,
OAuth provider or autonomous merge is required. See the
[inbox architecture](../architecture/webhook-inbox.md) for implemented behavior.

Publish matching runtime and migration images from the same tested main commit
to the approved private Forgejo namespace. Record the binding hash, native
manifest digests and pipeline-run provenance. Verify with real PostgreSQL
before publication and confirm the target image platform by host inventory.
Deploy only the approved source commit/artifacts, never a floating tag. Limit
initial operation to one runtime on the Pi and one dedicated remote database. The provisional
runtime memory budget above is approved; approve remaining CPU, migration-memory,
disk, backup retention and ingress-rate budgets before provisioning. Exceeding a
budget or requiring a paid resource holds deployment for an owner decision.

PostgreSQL stays on a private network without a public port. Permit only HTTPS
POST `/webhooks/github` and the deliberately selected status-only health route;
deny other routes at ingress. Preserve signed raw bytes and required headers,
reject invalid certificates, bound request size and rate, and avoid body/header
logging. Receipt-only validation needs a webhook signing secret, not a GitHub App
private key or write token. Keep the Docker socket out of untrusted containers.

## Maintenance, failure and preservation

Serialize the entire deployment/maintenance operation per environment, including
manual operations. Quiesce ingress and stop runtime before schema maintenance.
Use a DDL migration identity for the separate `-migrate.jar`, followed by a
separate DML-only runtime identity. Inject secrets without tracked files, literal
command arguments or sensitive logs. Both executables use the same database URL
with dedicated `currentSchema` and matching engine schema; see
[persistence ownership](../architecture/control-plane-persistence.md).

Preserve data before maintenance and verify a bounded backup/restore drill in an
isolated database before relying on recovery. Restart tests must prove persistence
across application and host restart. Define backup ownership, frequency, retention,
restore-time/data-loss limits and a private storage destination before deployment.
A volume alone is not a backup. Do not treat the development Compose administrator
or disposable test volumes as deployment configuration.

There is one pre-release V1 schema, with no revision-to-revision upgrade path.
Checksum/schema incompatibility blocks deployment. Never clean, repair or recreate
the database automatically. Preserve required data and obtain explicit human
approval for any reinitialization. Application rollback is permitted only after
verifying schema and registered-workflow compatibility; it is not promised across
incompatible V1 revisions.

A migration, startup or health failure fails the pipeline and leaves ingress
closed. Report sanitized status and retain artifact identity for diagnosis; never
publish successful deployment status after failed verification. Keep incompatible
runtime stopped, preserve the database, and require an operator recovery decision.
Later ingress verification must check HMAC rejection, committed 202 receipts,
idempotent 200 redelivery and asynchronous classification with sanitized UUID/SQL
evidence; no raw payloads or sensitive logs belong in public evidence.

## Delivery and completion gates

#109 has no child-story dependencies. After its approved contract merges:
#110 packages artifacts, while #111 provisions persistence/hosting; #112 follows
#110, #113 follows #111 and #112, #114 adds HTTPS ingress, and #115 records live
receipt/restart evidence. None is completed by this planning document.

Verification for #109 is review of the approved decision record against actual
host inspection and baseline ancestry. Documentation/link checks verify the
written contract only; they do not establish host readiness. Operational runbooks
for deploy, inspection, redelivery, restart, backup/restore, ingress shutdown,
rotation and recovery must accompany their implementing stories. This milestone
proves receipt/classification, not Milestone 1 issue-to-PR automation.

## Implemented packaging boundary

[#110](https://github.com/skizzay/slickflow/issues/110) supplies matching JRE-only
runtime/migration images from one archived source revision, pinned base digests,
non-root identities and a disposable PostgreSQL 18.6 image smoke check. See
[build/run and verification instructions](../user-guide/control-plane-packaging.md).
Packaging does not publish artifacts, provision services or authorize deployment.

## Hosting configuration boundary

[#111](https://github.com/skizzay/slickflow/issues/111) supplies repeatable dedicated
database/role bootstrap (without schema creation), migrator-owned schemas and
repeatable post-migration runtime grants, remote-database Compose hosting, a read-only preflight
and private backup/isolated-restore tools. See the
[hosting guide](../user-guide/control-plane-hosting.md). Pi administration,
Debian 13/ARM64, Compose, Docker startup and memory containment were inspected.
Active/saved boot flags differ. The admin reports dedicated database ownership,
LDAP logins, private TLS/network restrictions and secret delivery verified on
PostgreSQL 18.6. Application startup, backup/restore and controlled host-reboot
persistence remain acceptance gates. No public ingress is added.

## Administrator account handoff — November 15

Under #111 the database admin agent reports completed LDAP account activation,
OpenBao custody/automated rotation, private DNS/TLS, separate protected consumer
files and positive/negative access verification. Runtime credentials belong only
on the Pi; migration credentials belong only on the database server. The admin
runs the matching application migration executable there, not on the Pi.
Certificate selection/renewal follows the admin recommendation. Existing tenants
remain unchanged; admin reports the subsequent initial application deployment
completed as recorded below.

The [hosting guide](../user-guide/control-plane-hosting.md) defines the separate
recipes and project `slickflow`, matching the requested rotation registration.
The admin reports an installed register/deploy/status interface with shared
cross-host locks, supervised execution and explicit failure fences; use that
interface rather than one-host locking. Admin reports runtime startup/grants
verified; compatible update/recovery and host-restart evidence remain pending. Administrator-reported
account/coordination evidence is distinct from application validation.

## CI implementation boundary

The [CI guide](../user-guide/control-plane-ci.md) defines native PR verification
and main-only Forgejo publication with registry binding, commit, manifest
digest and run records (#112, #135, #148). Publication requires both architecture
checks and a trusted exact-main event. PR checks use read-only GitHub permissions
and receive no registry access. The first-party OpenBao adapter retrieves the
exact publisher secret after native smoke checks and confirms token
self-revocation before publication. Before #148 merges into the Epic, verify
the reviewed route and OpenBao policy configuration and authorized
[registry readiness checks](../user-guide/control-plane-ci.md#registry-readiness-and-first-main-publication),
including a disposable publisher push, digest inspection and pull and each
consumer's private pull. The administrator verified
[operator PAT rotation](../user-guide/control-plane-ci.md#forgejo-pat-rotation).
Automated Forgejo PAT rotation is deferred to
[#151](https://github.com/skizzay/slickflow/issues/151). Under #139, verify
the exact-main GitHub OIDC exchange and first eligible main publication
after reviewed main integration.

## Forgejo deployment authorization

[#138](https://github.com/skizzay/slickflow/issues/138) consumes the approved
registry binding and the version 2 candidate record from
[release verification](../user-guide/control-plane-ci.md#verify-a-release-candidate).
The private authorization binds the registry hash, exact resolved ARM64 runtime
and amd64 migration references, native platform and role, reviewed main source,
verified publication run and attempt, and approved deployment configuration.
Keep the two private consumer identities separate from the publisher and provide
pull access through the administrator-managed OpenBao path. Before you authorize
deployment, record matching host preflights, verified consumer pulls and the
other [protected maintenance gates](../user-guide/protected-runner-probe.md#enrollment-and-release-approval).
Hold the operation if required evidence or access is unavailable, or if the
configuration, registry binding or manifest digests differ.

The [#138 policy validator](../../scripts/authorize_control_plane_deployment.py)
checks version 3 policy bytes pinned by an independently stored, current
and unrevoked owner approval. The policy binds the version 2 candidate digest,
reviewed integration receipt digest, source and configuration revisions, publication
run and attempt, registry and artifact identities, deployment workflow revision
and bytes, exact recipes and receipt overlay, private rendered configuration,
previous registration and observed runtime, and the exact bootstrap plan. The
validator reruns release selection, reads the checked-in recipes at the approved
configuration revision, compares the active enrolled workflow bytes and main
revision, and checks the authenticated deployment run and attempt against GitHub.
The policy independently pins the approved artifact source and current-main
workflow enrollment. An older artifact source must be an ancestor of the workflow
revision, with identical deployment workflow bytes at both revisions and the
approved workflow digest. Enrollment, authenticated dispatch and final main
readback use the workflow revision; publication/candidate re-verification uses
the original artifact revision. Different workflow bytes require a newly reviewed
compatible release. Main advancement requires a new exact workflow pin and owner
policy review, never a wildcard or automatic pin update. The broker independently requires owner approval and
admission for execution.

The broker also verifies both consumer pulls, compatible initialized database,
closed ingress, existing registration and fenced previous runtime. Host readiness
must be observed within one minute of final authorization under the deployment
and rotation locks. The policy records the owner-deferred backup status under
[#123](https://github.com/skizzay/slickflow/issues/123). Closed first-release
approval and its empty-source exception are ineligible.

Application tests exercise trusted and rejected fixtures. The administrator
reported acceptance of the composed broker/authorization/locked-worker path and
the actual local migration image on disposable PostgreSQL. Production installation,
real provider readiness and exact merged workflow enrollment remain pending before
dispatch. Preserve the existing deployment and
historical package access. Obtain owner approval for the concrete #139 release
and the separate preserving deployment before #140 live rollout.

## Corrected release after failed execution

A production recipe change must pass actual Docker execution of the production
Compose service definitions in disposable verification, then use newly reviewed
immutable source/artifact identities. Existing release revocation and failure
fences remain authoritative until deliberate admin reconciliation/recovery. Do
not retry a revoked release or silently advance an initial-only waiver pin. The
owner deferred backup/recovery work to [#123](https://github.com/skizzay/slickflow/issues/123);
record that status honestly and preserve the other execution/approval gates.

For the owner-deferred initial deployment, backup/restore status remains deferred
under [#123](https://github.com/skizzay/slickflow/issues/123); correcting the
recipe does not reinstate a backup blocker or mark recovery evidence passed.

## Current deployment and ingress boundary

The admin reports backend operation completion for corrected artifact revision
`374b4d1bc3a5629f0bfe5065eee12ec64f5e8c5f`, current Pi loopback health UP,
registered immutable runtime identity and verified ownership/runtime/default grants.
Actions run `44942443475` attempt 1 was cancelled; the independently reconciled
backend outcome must not be replaced by a fabricated Actions success. Obsolete
queued attempt 3 was cancelled without another runner or migration. Initial-release
approval is closed and cannot authorize updates to initialized state.

On November 24, 2026, the operator reported approved HTTPS receipt-only ingress
active with the same runtime artifact and reviewed overlay configuration revision
[`93449239`](https://github.com/skizzay/slickflow/commit/93449239b4f5b5a4d7f3da43f6232d38a061f319).
A real, signed GitHub issue delivery reached the inbox and was durably classified as
`ISSUE`. The owner accepted that result as the receipt MVP. Reception and
classification were enabled. Execution, approved-event dispatch, manual approval
and workers were disabled. Public health remained unexposed. Backup remains
owner-deferred under [#123](https://github.com/skizzay/slickflow/issues/123).
Deduplication, pending-work restart, broader maintenance and credential
rotation/reconnect, host reboot and recovery acceptance remain unverified.

The [receipt-only overlay](../user-guide/github-webhooks.md#hosted-receipt-only-configuration-114)
defines the reviewed runtime configuration and disposable checks. Preserve the
existing receipt route and accepted data through the admin/operator boundary.

## Goal 1 workflow inventory and preservation

Current v0.1.0 operational acceptance records zero application registrations and
engine definitions, preserved transition evidence, a controlled runtime restart
and signed public receipt/classification with execution disabled. See the
[dated acceptance record](../research/control-plane-live-acceptance-140.md) and
[owner summary](https://github.com/skizzay/slickflow/issues/140#issuecomment-7722805312).
The scoped bootstrap removal is complete and must not be replayed. The following
original-state checks define the guarded transition/reconciliation contract;
they are not a claim that a bootstrap definition remains installed.

[Story #137](https://github.com/skizzay/slickflow/issues/137) supplies the tested
read-only inventory and preserving transition plan. The owner provided an initial
query export; SlickFlow subsequently verified the deployed bootstrap resource and
its stored references directly through the existing database connection. The
pre-transition registration and deployed resource matched the packaged bootstrap source. No other
definitions or resources share its deployment, and the inspected domain and engine
tables contain no dependent work. Operational identities, hashes, counts and the
exact removal scope remain in the owner-controlled evidence and approval record.

A disposable run of the packaged migrator reproduced the stored V1 and engine
schema identities. Matching identities do not replace the final release's live
schema/grant validation, expected prior runtime/configuration binding or fresh
reference checks. The history-level property was not present; the readback proves
absence of stored history, not that execution never occurred or a particular
history configuration was active.

The owner approved the exact bootstrap removal plan for implementation on
November 29, 2026. This approval does not authorize a production deletion, release,
PR merge or deployment. The exact eligible main release/configuration and
maintenance operation require separate approval through #138/#140.
[Read-only inventory](../user-guide/control-plane-hosting.md#read-only-workflow-inventory)
describes that capture.

The source of the previously reported runtime registers a packaged bootstrap
workflow at startup. The direct identity and resource checks confirmed that source behavior.
The [workflow-free startup](../architecture/control-plane-persistence.md#workflow-free-startup)
preserves stored registrations and definitions, so changing the runtime alone
would leave the observed workflow registered. The approved preserving transition
uses the existing database and removes only the unused bootstrap registration
and its matching engine deployment if the identity and reference checks confirm
that scope. Hold the transition for review if identity, dependency,
or compatibility evidence is missing or unexpected.

1. Before execution, privately recheck the sole domain registration and Flowable definition and
   deployment to the known packaged bootstrap version and resource. Check that
   no other definitions or resources that need preservation share the
   deployment. Verify zero dependent runtime instances, manual approvals,
   stored runs and retained engine history. Confirm history settings and
   retention so the zero historic count can be interpreted correctly.
2. Use the [bounded bootstrap removal](../user-guide/control-plane-hosting.md#preserving-transition-to-a-workflow-free-service)
   under the active broker locks with ingress closed and the old runtime and all
   writers fenced. Bind the exact plan, compatible main release and expected prior
   runtime/configuration to separate owner approval. Verify the exact original
   state and preservation fingerprint, and retain that readback in the durable
   broker operation record. The one-shot operation rechecks these inputs under
   database table locks and removes the scoped deployment and registration using
   non-cascading Flowable deletion and one transaction. Preserve the inbox,
   all other data, ownership, grants and unrelated tenants. An interrupted
   operation requires a matching original or target readback against the
   recorded preservation evidence. Keep the old runtime fenced after removal
   because it would reseed the workflow.
3. Verify the deployed artifact and receipt-only configuration, owner-approved
   preservation evidence and health. Check zero domain workflow registrations
   and zero deployed engine definitions after startup and restart.

The inventory is read-only. [#138](https://github.com/skizzay/slickflow/issues/138)
provides application authorization and preservation controls with disposable
PostgreSQL and provider fixtures. The operator applies the
specific owner-approved plan through the
[#140 rollout](https://github.com/skizzay/slickflow/issues/140) and independently
verifies the running state. Backup deferral and the receipt MVP stay in effect.
