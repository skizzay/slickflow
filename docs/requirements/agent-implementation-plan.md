# Agent implementation plan

Tracks [Epic #178](https://github.com/skizzay/slickflow/issues/178) and the
[proposed architecture](../architecture/durable-agent.md). On 2026-12-27 the
owner explicitly requested child issues, epic-based branches, native Development
links, issue relationships and closure after merged implementation PRs.
This authorizes the breakdown; it does not approve unresolved operating choices,
production operations, automatic merges or final epic-to-main integration.

## Branch and review contract

The existing `epic/178` branch was created from reviewed main commit
`c3a0594441440e1c9dc5f086b4d199e258ce92c8`. Keep it as the integration base.
[Draft epic PR #179](https://github.com/skizzay/slickflow/pull/179) targets main
and remains draft until delivery and final human review are complete.

Every story has a native parent relationship to #178 and an issue-linked branch
created from the epic planning commit. Branches are placeholders for implementation,
not evidence that blocked work has started. Before coding, update the story branch
from the latest reviewed epic head containing its merged prerequisites. Story PRs
must target `epic/178`, never main or a sibling story. Do not recreate an active
branch merely to repair its association.

Every PR must have a verified native link in the corresponding issue's Development
section, not just a prose reference. Creating a PR may replace its issue-linked
branch entry with a PR entry; verify the implementation head and target afterward.
If retroactive branch linking is unavailable, use the native PR association and
report that fallback. Request Copilot review when marking ready and verify the
request or report unavailability. Copilot is non-blocking under the owner's
explicit instruction; retain required human review and exact-head/base merge approval.

The [reusable delivery adapter](../user-guide/story-delivery.md), invoked with
SlickFlow's explicit project arguments, supports its story-to-epic PRs by matching
the story's native parent to its target.
This plan still fixes #178's story PRs to `epic/178`; generic tooling does not
change its scope, dependencies or approval gates or activate other Epics.

## Current integration status

#180 delivered through PR #195 and #181 through PR #196, both merged into
`epic/178`. #182 delivered the independent service/storage foundation through PR #197, merged
as `70a896946cc031058ec428d19760b6f7bc35e97e`. #183 delivered through PR #199, merged as
`abac589da742c1f2819bf125a3caadf767c5caa8`; live qualification remains an operating
gate. #184 delivered gated authenticated metadata and submission routes through
PR #200, merged as `20677433bbf2086f387f03bfa89b3437b3fe5be8`.
#185 delivered the [bounded turn dispatcher](../user-guide/agent-dispatch.md)
through PR #201, merged as `543ce279ccd069caa4aa33b18aafccd002ab100e`.
#186 delivered guarded run controls and pre-inference recovery through PR #202,
merged as `75c35b954a63ef15d849f79e76b1d112bd6a7230`. #187 delivered
authorized history, SSE replay and explicit retention-gap responses in PR #203,
merged as `c00da2a0a793b3fddc4f5b542e1dc9bc18d9315d`. #188 delivered
project-scoped artifact promotion, orphan cleanup and guarded workspace recovery
in PR #204, merged as `25d61bc862cb6a2feb7ce6324bac95ca981c5345`. #189 starts
with the PostgreSQL snapshot provenance contract. The [foundation guide](../user-guide/agent-persistence.md)
describes storage limits; the [model guide](../user-guide/agent-model-profiles.md)
describes disabled-by-default registry/inference foundations and pending live qualification. All subsequent capabilities and final Epic
integration still require their own delivery and review.

## Order and dependencies

The table is a deterministic recommended implementation order. A story is eligible
only after every listed dependency has delivered and merged into its appropriate
integration branch. Issue closure alone is not dependency evidence. Independent
eligible stories can proceed without inventing additional dependencies. The
SlickFlow integration lane remains blocked on #129/#130 and the exact additional
worker capabilities identified before its implementation; this plan does not
reprioritize those Epics or break them down.

| Order | Story and observable outcome | Direct prerequisites | Implementation branch |
|---|---|---|---|
| 1 | [#180 — Confirm agent operating contract and owner-controlled execution limits](https://github.com/skizzay/slickflow/issues/180) | None; owner decisions still apply | `story/180` |
| 2 | [#181 — Enforce agent story PR linkage, epic targets and merge-driven issue closure](https://github.com/skizzay/slickflow/issues/181) | None; owner decisions still apply | `story/181` |
| 3 | [#182 — Persist agent sessions and atomic execution checkpoints in a dedicated PostgreSQL schema](https://github.com/skizzay/slickflow/issues/182) | [#180](https://github.com/skizzay/slickflow/issues/180), [#181](https://github.com/skizzay/slickflow/issues/181) | `story/182` |
| 4 | [#183 — Load immutable llama.cpp model profiles and validate inference compatibility](https://github.com/skizzay/slickflow/issues/183) | [#180](https://github.com/skizzay/slickflow/issues/180), [#182](https://github.com/skizzay/slickflow/issues/182) | `story/183` |
| 5 | [#184 — Expose authenticated durable session and run submission APIs](https://github.com/skizzay/slickflow/issues/184) | [#182](https://github.com/skizzay/slickflow/issues/182), [#183](https://github.com/skizzay/slickflow/issues/183) | `story/184` |
| 6 | [#185 — Execute a bounded durable conversation turn through llama.cpp](https://github.com/skizzay/slickflow/issues/185) | [#184](https://github.com/skizzay/slickflow/issues/184) | `story/185` |
| 7 | [#186 — Resume interrupted inference safely and implement pause and cancellation](https://github.com/skizzay/slickflow/issues/186) | [#185](https://github.com/skizzay/slickflow/issues/185) | `story/186` |
| 8 | [#187 — Stream authorized committed session events with reconnect cursors](https://github.com/skizzay/slickflow/issues/187) | [#184](https://github.com/skizzay/slickflow/issues/184), [#185](https://github.com/skizzay/slickflow/issues/185) | `story/187` |
| 9 | [#188 — Preserve project artifacts and detect workspace loss during resume](https://github.com/skizzay/slickflow/issues/188) | [#180](https://github.com/skizzay/slickflow/issues/180), [#182](https://github.com/skizzay/slickflow/issues/182) | `story/188` |
| 10 | [#189 — Compact long sessions into versioned context with traceable source coverage](https://github.com/skizzay/slickflow/issues/189) | [#186](https://github.com/skizzay/slickflow/issues/186), [#188](https://github.com/skizzay/slickflow/issues/188) | `story/189` |
| 11 | [#190 — Execute bounded allowlisted tools in isolated workers through an authenticated contract](https://github.com/skizzay/slickflow/issues/190) | [#180](https://github.com/skizzay/slickflow/issues/180), [#186](https://github.com/skizzay/slickflow/issues/186), [#188](https://github.com/skizzay/slickflow/issues/188) | `story/190` |
| 12 | [#191 — Persist and reconcile the sequential agent tool loop across crashes](https://github.com/skizzay/slickflow/issues/191) | [#190](https://github.com/skizzay/slickflow/issues/190), [#189](https://github.com/skizzay/slickflow/issues/189) | `story/191` |
| 13 | [#192 — Package the agent and document safe remote hosting prerequisites](https://github.com/skizzay/slickflow/issues/192) | [#187](https://github.com/skizzay/slickflow/issues/187), [#191](https://github.com/skizzay/slickflow/issues/191) | `story/192` |
| 14 | [#193 — Bridge authorized SlickFlow activities to durable agent runs and results](https://github.com/skizzay/slickflow/issues/193) | [#191](https://github.com/skizzay/slickflow/issues/191), [#129](https://github.com/skizzay/slickflow/issues/129), [#130](https://github.com/skizzay/slickflow/issues/130) | `story/193` |
| 15 | [#194 — Verify the integrated agent's remote resume and recovery acceptance](https://github.com/skizzay/slickflow/issues/194) | [#192](https://github.com/skizzay/slickflow/issues/192), [#193](https://github.com/skizzay/slickflow/issues/193) | `story/194` |

```mermaid
flowchart TD
    S180["#180 decisions"]
    S181["#181 delivery"]
    S182["#182 persistence"]
    S183["#183 models"]
    S184["#184 api"]
    S185["#185 inference"]
    S186["#186 resume"]
    S187["#187 events"]
    S188["#188 workspace"]
    S189["#189 context"]
    S190["#190 worker"]
    S191["#191 tools"]
    S192["#192 packaging"]
    S193["#193 integration"]
    S194["#194 acceptance"]
    E129["#129 registration"]
    E130["#130 execution"]
    S180 --> S182
    S181 --> S182
    S180 --> S183
    S182 --> S183
    S182 --> S184
    S183 --> S184
    S184 --> S185
    S185 --> S186
    S184 --> S187
    S185 --> S187
    S180 --> S188
    S182 --> S188
    S186 --> S189
    S188 --> S189
    S180 --> S190
    S186 --> S190
    S188 --> S190
    S190 --> S191
    S189 --> S191
    S187 --> S192
    S191 --> S192
    S191 --> S193
    E129 --> S193
    E130 --> S193
    S192 --> S194
    S193 --> S194
```

## Merge-driven closure

GitHub closing keywords are not sufficient for PRs targeting a nondefault branch.
See [GitHub's linking rules](https://docs.github.com/en/issues/tracking-your-work-with-issues/using-issues/linking-a-pull-request-to-an-issue).
#181 provides [advisory CI, mandatory trusted-operator validation and explicit delivery reconciliation](../user-guide/story-delivery.md).
The owner selected advisory CI on 2026-12-27. Before every merge and closure,
operators select frozen, independently reviewed epic code; candidate scripts, tests
and workflow checks cannot authorize their own delivery. Pre-merge validation
matches exact expected head/base pins. Closure matches accepted delivery pins and
closes only the verified merged child. The guide defines the first source-installation
bootstrap: explicit exact-head/base human review and trusted GitHub readback before
#181 merge, then closure from the newly reviewed epic code. No default-branch
bootstrap or branch-flow exception is authorized.

For every story, verify the actual merged PR, `epic/178` base, expected head,
native Development link and completed acceptance, then close that child issue as
completed while retaining its merged PR association. Retry closure idempotently.
The delivered path is an explicit operator command with acceptance attestation,
not a privileged automatic workflow. Never close from a draft/open/closed-unmerged
PR or close the parent Epic because a child merged. The workflow is read-only and
advisory; it does not install branch protection or provide an independent gate.
The mandatory operator step cannot be replaced by a green candidate check.

The parent #178 closes only after all accepted outcomes and dependencies are
verified and its final epic PR merges with human approval. The existing draft
#179 is the final integration vehicle, not permission to merge planning alone.

## Delivery and verification gates

Each child issue defines scope, exclusions, tests and documentation responsibilities.
Implement the smallest coherent outcome; keep atomic checkpoint/reconciliation
invariants with their failure tests. Update the canonical architecture, affected
consumer/requirements guides and category indexes in the same implementation PR.
Executable documentation examples must exercise exact shared tested source.

#180's [operating contract](agent-operating-contract.md) captures owner inputs
without exposing private infrastructure or secrets. Accepted development defaults
are distinct from unresolved hosting choices, which keep affected capabilities
unavailable.
Missing hardware/model credentials cannot be replaced by fabricated qualification;
isolated fixtures enable development but do not prove hosted acceptance. #192
packages and verifies disposable infrastructure; it does not provision production.
#194 verifies the integrated result and reports all unexecuted checks explicitly.
Runtime behavior remains proposed until implemented and verified.
