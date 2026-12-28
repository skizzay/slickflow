# Roadmap

The active roadmap has three goal-level Epics. **#128 has delivered its operational
outcome; its final owner acceptance remains unconfirmed by the linked acceptance
record. #129 has an owner-authorized story breakdown (#164–#173); #130 remains
blocked until #129 is fully delivered, independently adopted, accepted and closed.**
Child stories are created only after the corresponding owner review. Epic creation,
backlog cleanup and this document do not approve implementation, deployment,
execution activation or merge.

| Order | Epic | Intended outcome |
|---|---|---|
| 1 | [#128 — Live control plane, no registered workflows](https://github.com/skizzay/slickflow/issues/128) | A main-built release is actually deployed and healthy with an empty workflow registry; startup/restart does not seed definitions. |
| 2 | [#129 — Register and activate repository-owned workflows](https://github.com/skizzay/slickflow/issues/129) | Authorized workflow lifecycle operations with project ownership, validation, version identity and preserved history; registration starts no execution. |
| 3 | [#130 — Trigger execution and advance the next step](https://github.com/skizzay/slickflow/issues/130) | Start or resume the correct registered workflow/run safely, using a trigger model to be discussed with the owner before story breakdown. |

## Integrated deployment baseline

[PR #132](https://github.com/skizzay/slickflow/pull/132) merged the delivered
`epic/108` baseline into `main` at
`c5086d00953b16170fae1ccab4ba3473e589681b`. Packaging, native CI, hosting,
persistence grants and receipt-only ingress configuration are retained. This
roadmap change follows that integration; it does not replace the delivered code.
The prior deployment tracker is historical integration evidence, not a fourth
new goal or renewed story plan.

## Goal 1 — Live control plane with no registered workflows

Reuse the deployed Spring Boot/PostgreSQL foundation and accepted live webhook
receipt/classification evidence. A webhook can be stored and classified without
registering a workflow or starting work. Keep execution disabled.

The [workflow-free runtime](../architecture/control-plane-persistence.md#workflow-free-startup)
supports normal startup and restart with zero registered workflows and preserves
retained data and history. Goal 1 operational acceptance is recorded for v0.1.0:
health and independently empty application/engine inventories, controlled restart
and signed GitHub receipt/classification passed. See the
[acceptance record](../research/control-plane-live-acceptance-140.md) for evidence
and limits. All child stories and final documentation are integrated. The #128
issue is closed, but its final-acceptance description still records owner
acceptance as pending; closure alone is not evidence of that approval. Operational
acceptance supplies no standing approval for future operations. See the
[live inventory and preservation decision](control-plane-deployment.md#goal-1-workflow-inventory-and-preservation)
for #137 and the separate rollout gates.

### Goal 1 delivery breakdown

The owner authorized ten small stories under #128: delivery/release rules #133,
workflow-free startup #134, main-only publication #135, main protection #142,
release verification #136, Forgejo registry migration #148,
live inventory/preservation plan #137, deployment authorization #138, actual main
release publication #139, and live rollout/empty-registry readback #140. Exact
acceptance/dependencies remain in those issues and their native parent links.

CI/check coverage #135 precedes main protection #142; release verification #136
consumes the agreed protection and reviewed-integration evidence. Main protection
must be active and verified before release-candidate integration and #139's first
eligible main release. Repository-setting authorization and verified readback
are separate from this plan.

[#148](https://github.com/skizzay/slickflow/issues/148) integrates the
private Forgejo publication and verification path after #135 and #136. Its
pre-merge checks cover registry readiness, including authorized disposable
publisher and consumer operations. #138 then prepares and tests the deployment
authorization and exact-main enrollment contract. After reviewed integration
into main, #139 verifies the live GitHub OIDC exchange and first eligible
main publication. #140 consumes the exact approved release and preservation
plan. The operator rotation procedure is verified for the first Epic.
[Automated rotation #151](https://github.com/skizzay/slickflow/issues/151) is
outside the Epic's dependencies.

Reviewed implementation lands through story → epic → main. Then a verified main
release is published and separately authorized for deployment. Keep the Epic open
through live acceptance; it need not be closed before its main release can exist.
Creating these stories or merging planning guidance does not approve a production
operation. The [release contract](branching-and-versioning.md#goal-1-release-contract-133)
records the owner-approved immutable vX.Y.Z convention beginning with v0.1.0,
with separate exact-candidate release and deployment approvals.

## Goal 2 — Workflow registration and unregistration

Each project owns its workflow definition and toolchain steps. Different C++, Java,
Python and mixed-language projects can use different sequences without requiring a
new control-plane implementation per project. Reusable activities/templates may
be shared. SlickFlow Developer is project-independent.

The proposed [v1 lifecycle contract](workflow-lifecycle.md) defines the bundle,
source/authority, API, immutable version, separate activation and retirement
semantics for implementation in #165–#173. #164 supplies the contract and
[consumer journey](../user-guide/project-workflows.md); it implements no endpoint.
SlickFlow's own development workflow is a static authoring target in #129, while
a separate repository must independently adopt the lifecycle using the guide.
Real starts, workers, callbacks and concurrent-instance/version-update execution
wait for #130 after #129 closes. Unregistration does not imply destructive
engine-history deletion. Registering or unregistering a workflow does not execute
it; unregistering the last one leaves a healthy service.

### Workflow lifecycle delivery and verification

This is the acceptance plan, not a report of completed tests. Each implementing
story must update current-status documentation and exact-example tests together.

| Promise | Required evidence | Owner |
|---|---|---|
| Repository ownership and scoped operations | Two-repository identity/isolation tests; actual issuer/source access preflight. | #165 |
| Supported reproducible bundle and clear errors | Exact shared-source valid/invalid examples, bounds/digest/resource/declaration validation; reject self-loops, multi-node cycles and loop/multi-instance characteristics, accept acyclic forward remediation stages. | #166 |
| Immutable inactive registration | Database/Flowable atomicity, duplicate/conflict tests, retained content and restart; zero execution effects. | #167 |
| Public registration and inspection | Authenticated API integration checks using the actual consumer interface. | #168 |
| Separate activation/replacement | Revision/replay/concurrency, restart and unchanged-reference fixtures; zero process/job effects. | #169 |
| Retirement/restoration and empty healthy registry | Public lifecycle tests, retained versions/history, restart and last-workflow retirement. | #170 |
| Instructions match behavior | Every exact snippet/shared source tested; full supported lifecycle journey; troubleshooting/permissions documented. | #171 |
| Usable released service | Exact main-built release and compatible deployment/health/receipt evidence; execution remains disabled. | #172 |
| Another project can adopt it | Independent repository follows the published guide; fix all undocumented gaps and retain sanitized results. | #173 |
| Real starts/concurrency/versioned callbacks | Real performer execution and instances using their pinned versions. | #130, only after #129 closes |


## Goal 3 — Start and advance execution

Discuss the trigger model with the owner before defining stories: manual commands,
APIs, events or webhooks are choices, not settled requirements. Decide start versus
resume behavior, workflow/version/run/activity correlation, verified activity
completion, approvals, initial executor and failure/retry/cancellation semantics.
Flowable remains the architecture's sequencing boundary; workers execute assigned
activities. An issue or agent assertion cannot manufacture approval or verified
operational completion.

The longer-term direction includes distinct SlickFlow Developer and Skizzay SRE
identities serving multiple projects, with project-owned workflows and durable
request/result coordination that removes manual developer/admin document handoffs.
This is retained direction, not a requirement to build a complete autonomous
issue-to-PR/SRE platform in the first execution slice. Project configuration cannot
grant credentials or bypass approval, execution isolation or human merge authority.

## Review and delivery policy

Review the three Epic outcomes, exclusions, decisions and ordering first. Create
stories only after the owner has reviewed the corresponding Epic and agreed its
scope. Historical stories are reference material, not an approved delivery plan or
automatically satisfied dependencies. Reuse verified existing implementation;
check actual integration before relying on it. Preserve small reviewable changes,
meaningful tests, necessary documentation and human merge gates.

## Deferred concerns and evidence limits

Broader worker/Codex execution, branch/PR publication, planning/DAG scheduling,
review/remediation, feedback/skill learning, release automation, cloud adapters and
branding work are outside the immediate Epic-only roadmap unless explicitly
reprioritized. Backup remains owner-deferred and is not a restored MVP blocker.
Portable operating roles/break-glass design, host-reboot, rotation and recovery
acceptance remain future concerns, without unperformed checks being marked passed.

The owner accepts the live receipt/classification service as the receipt MVP.
This does not establish an empty registry, full issue-to-PR automation, every
previous operational acceptance criterion. The completed #108 epic-to-main
integration is recorded separately above.

The [2026-11-26 consolidation record](../research/roadmap-reset-2026-11-26.md)
preserves the retired issue map and earlier roadmap. Closed superseded issues are
not completed-feature evidence. Existing architecture/contract documents describe
implemented capabilities or longer-term proposed design, not extra active Epics.

## Reusable development performers and agent implementation

The [shared performer boundary](../architecture/workflow-boundaries.md#reusable-performers-and-model-selection)
separates project-owned work, independently swappable agent implementations and
inference backends, authorized model/profile choice and trusted publication tools.
#178 supplies a durable agent implementation and recovery contract; its initial
backend is an implementation choice, not a restriction in the shared workflow
contract. #129 validates/retains static declarations without an agent or inference
service being online. #130 owns authorized
invocation, pinned-instance correlation and results after #129 is fully accepted
and closed. #178's independent service work can proceed, while its #193 workflow
bridge depends on accepted #129/#130 delivery and its existing agent prerequisites.
The agent service's run budget does not limit a workflow definition to one instance.

#175 and unmerged PR #177 are superseded by these existing contracts; no new
stories or delivery prerequisites are introduced. GitHub App/OpenBao setup and
prototype authentication evidence do not establish completed runtime invocation
or trusted publishing integration. No new deployment, tool grant, automatic
model fallback or autonomous merge is authorized.
