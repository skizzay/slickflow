# Roadmap

The active roadmap has three goal-level Epics. **#128 has been reviewed for story
breakdown; #129 and #130 still await owner review and have no stories.**
Child stories are created only after the corresponding owner review. Epic creation,
backlog cleanup and this document do not approve implementation, deployment,
execution activation or merge.

| Order | Epic | Intended outcome |
|---|---|---|
| 1 | [#128 — Live control plane, no registered workflows](https://github.com/skizzay/slickflow/issues/128) | A main-built release is actually deployed and healthy with an empty workflow registry; startup/restart does not seed definitions. |
| 2 | [#129 — Register/unregister project-defined workflows](https://github.com/skizzay/slickflow/issues/129) | Authorized workflow lifecycle operations with project ownership, validation, version identity and preserved history; registration starts no execution. |
| 3 | [#130 — Trigger execution and advance the next step](https://github.com/skizzay/slickflow/issues/130) | Start or resume the correct registered workflow/run safely, using a trigger model to be discussed with the owner before story breakdown. |

## Agent Epic with owner-authorized story breakdown

[#178 — Durable remote agent with configurable llama.cpp models](https://github.com/skizzay/slickflow/issues/178)
has owner-authorized child stories #180–#194. The
[implementation plan](agent-implementation-plan.md) lists their order, dependencies,
epic/story branch flow, native Development links and merge-driven closure policy.
Its [architecture](../architecture/durable-agent.md) distinguishes the #182 storage
foundation, #183 model profiles, #184 authenticated intake and #185 opt-in
text turn dispatch, #186 guarded run controls and pre-inference recovery, and
#187 pagination and reconnectable streaming of committed events. #188 adds
managed local artifacts and snapshot recovery for required workspace files.
Ambiguous outcome recovery and tool execution remain proposed. Live model
selection and qualification remain owner-gated.
Operating decisions are tracked in #180's [operating contract](agent-operating-contract.md);
development defaults are accepted, and no production operation or final merge
is authorized. Ordering relative to #129/#130 is unchanged: independent agent work
can proceed, while #193's workflow integration depends on those accepted contracts
and merged delivery plus required worker capabilities. This additional Epic does
not reprioritize the three existing goals.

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
and limits. Reviewed documentation integration and owner final Epic acceptance
remain; this record does not auto-close #128. See the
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

Agree the definition/source contract, registration interface, authorized actors,
validation/version semantics and the effect of unregistration on referenced
versions/history/runs during Epic review. Unregistration does not imply destructive
engine-history deletion. Registering or unregistering a workflow does not execute
it; unregistering the last one leaves a healthy service.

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

## Shared reusable-agent requirements

#175 and unmerged PR #177 are superseded; their useful scope is retained in the
[existing performer boundary](../architecture/workflow-boundaries.md#reusable-performers-and-model-selection)
and [durable-agent design](../architecture/durable-agent.md#development-role-and-runtime-choice).
Agent implementations and inference backends are independently swappable behind
their respective ports. #178 supplies a durable agent implementation with its
approved initial inference adapter; the shared workflow contract does not bind
all agents to that backend. Model/profile choices require compatible authorized
bindings, without silent fallback or inferred publication authority. Project workflows own development
steps and use generic capabilities rather than per-project agent applications.

#129 owns static declarations and remains independent of agent availability.
#130 owns workflow invocation/results and starts only after #129 is accepted and
closed. #193 retains its dependencies on #191, #129 and #130; independent agent
service work does not reprioritize those gates. No new stories, resource budgets,
write permissions or deployment authorization follow from this consolidation.
