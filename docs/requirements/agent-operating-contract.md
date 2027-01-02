# Agent operating contract

Tracks [story #180](https://github.com/skizzay/slickflow/issues/180), under
[Epic #178](https://github.com/skizzay/slickflow/issues/178). This is the canonical
record of operating choices for the [proposed agent](../architecture/durable-agent.md).
It distinguishes owner instructions, accepted development defaults and unresolved
hosting inputs. **The owner confirmed the development defaults below on 2026-12-27.**
The confirmation was given in the implementation conversation. The
[agent-recorded decision summary](https://github.com/skizzay/slickflow/issues/180#issuecomment-8132608478)
provides its public reference without exposing private operating inputs; it is
not a separate human approval submitted through GitHub.
The contract does not provision infrastructure, grant execution authority or claim
that proposed runtime safeguards are already implemented.

## Confirmed requirements

The owner's requests, recorded in Epic #178 and its child issues, establish these
requirements:

- The agent uses configurable llama.cpp models and supports remote access.
- Durable sessions and restart/resume use the existing SlickFlow PostgreSQL
  database. Reuse of that service does not grant the agent the control plane's
  database identity or permission to change its schemas.
- Child implementation branches start from the epic branch and their PRs merge
  back into it. Native issue relationships, Development links and verified
  merge-driven child issue closure follow the
  [implementation plan](agent-implementation-plan.md).
- The owner authorized implementation to begin. Dependencies still require
  merged delivery; this instruction does not grant production deployment or
  final epic-to-main approval.

Repository constraints remain in force: isolated execution, no Docker host socket
inside untrusted containers, bounded authority, no secrets or sensitive execution
material in public source/evidence, and no model-generated approval.

## Accepted development defaults

The owner explicitly confirmed these defaults in the implementation conversation
on 2026-12-27. They authorize the bounded development contract; they do not select
a hosted identity, endpoint, model, machine or retention policy. Runtime enforcement
remains proposed until the corresponding implementation stories deliver it.

| Choice | Accepted value | Remaining gate |
|---|---|---|
| Initial users | One human user, with project/resource authorization retained in the design | Hosted account/subject/project mapping remains unresolved |
| Execution concurrency | One active run across all sessions and instances of the initial agent service | Hosted dispatch remains unavailable until required identities, budgets and model are selected |
| Initial tools | Repository reads, edits and tests in isolated containers within an assigned workspace | Concrete tool schemas, limits and workspace boundaries must be approved before execution |
| GitHub writes | Require explicit authority for the intended operation and current assignment | No repository credential or write capability is granted by session ownership |
| Deployment and infrastructure writes | Require separate owner authorization for the exact target and operation | Disabled; implementation authorization alone is insufficient |

Repository edits and tests are bounded capabilities, not unrestricted shell or
network authority. Concrete tool names, argument schemas, filesystem scope,
credentials, network access, resource limits and approval lifetime must be explicit
in the approved tool policy before a real assignment executes.

The accepted run limit is service-wide, separate from the architecture's
one-nonterminal-run-per-session constraint. The proposed dispatcher must persist
and serialize admission across service instances, retaining capacity while prior
execution or effects remain unresolved; an in-memory semaphore or per-session
index alone is insufficient. See the
[dispatch admission design](../architecture/durable-agent.md#execution-and-session-resume).
Story #185 implements enforcement; this contract does not claim it exists today.

Sequential tool calls are an existing proposed architecture safeguard, not an
additional owner-confirmed concurrency choice. They remain part of the proposed
tool-loop design until explicitly changed through its policy and review process.

## Unresolved operating inputs

Record nonsecret selections and approval evidence in #180. Keep sensitive host
details, identity claims, private repository data and credential values out of
the public issue and repository; refer to protected runtime configuration or
secret references instead.

| Decision | Owner input needed | Required behavior while unresolved |
|---|---|---|
| Agent/worker/inference hosts | Available CPU, RAM, GPU/VRAM, disk, architecture and component placement; private inventories may remain outside GitHub | Use disposable local/test infrastructure; do not claim hardware qualification or deploy |
| Model profiles | Initial model artifact and digest, runtime/template identity, trusted endpoint alias and capability qualification | No default model or silent fallback; real inference remains unavailable |
| Remote exposure | Private network/VPN or authenticated internet-facing endpoint, TLS ownership and nonsecret endpoint identity | No public listener or unauthenticated inference exposure is provisioned |
| Identity provider | Existing external provider, issuer/audience, initial subject and project mapping through protected configuration | Deny hosted user/service/worker access; no permissive or mock authentication in hosted mode |
| Shared PostgreSQL capacity | Approved schema/migration ownership, separate role/pool limits and capacity budget | Test migrations against disposable databases only; no live grants, migration or search-path changes |
| Workspace and artifacts | Approved repositories, storage location, permitted paths, snapshot requirements and access ownership | No host filesystem discovery or real repository assignment; missing workspace identity blocks file-dependent work |
| Execution budgets | Run wall time, step/token/output limits, tool time/resources and retries | Real execution disabled when a required budget is absent; test fixtures supply bounded values |
| Retention | Event/artifact/receipt lifetimes, deletion authority and retention dependencies | No hosted data collection or scheduled destructive cleanup; preserve test isolation |
| Backup and recovery | Responsible operator, recovery objectives, protected backup destination and restore verification | No hosted durability/restore acceptance claim; existing SlickFlow backup decisions remain unchanged |
| Initial tool policy | Concrete allowlist, network/filesystem restrictions and approval evidence for sensitive effects | Unlisted or ambiguous effects are denied; model output cannot broaden policy |

Failing closed means rejecting or keeping the affected capability unavailable;
it does not mean guessing an operating value or silently discarding data. Missing
production inputs need not prevent isolated development of unrelated adapters,
domain rules and recovery tests after their story dependencies are met.

## Delivery gates

The [implementation plan](agent-implementation-plan.md) remains authoritative for
story ordering. #180 has no child-story prerequisites, but its outcome requires
owner review of this contract and an honest record of unresolved choices. The
owner confirmed the bounded development choices while explicitly deferring hosting
selections; those unresolved gates remain in force. The story PR targets `epic/178`; only merged delivery satisfies #182's dependency.

The confirmed development contract allows eligible isolated implementation after
merged prerequisites while keeping deferred hosting selections fail closed. This
is not hosted acceptance. Before real inference, worker execution or remote
exposure, resolve the corresponding
rows above and verify the implemented safeguards. #192 supplies packaging and
hosting prerequisite checks; #194 supplies integrated acceptance evidence.

No deployment, live database operation, new credential grant, workflow activation,
merge or final Epic acceptance follows automatically from a completed checklist
or model response. Approval evidence must identify the actor, intended operation
and relevant immutable configuration/assignment. Changed authority or inputs
require revalidation.

## Verification and exclusions

This contract contains prose and decision tables, with no executable SQL, YAML,
commands or code examples. Its documentation checks validate relative links and
consistency with the architecture and implementation plan; they do not establish
owner approval or runtime enforcement. When executable configuration examples are
introduced, their exact shared source must be exercised by unit tests and the
relevant isolated integration checks.

Provisioning, collecting secrets in GitHub, model training and implementing
workflow registration/execution are excluded from #180. Current architecture and
consumer operating guides must distinguish proposed safeguards from implemented
and verified behavior as delivery proceeds.

## Shared development and publication boundary

The [reusable performer contract](../architecture/workflow-boundaries.md#reusable-performers-and-model-selection)
applies to this service through separate agent-invocation and inference adapter
boundaries. Projects own development steps; the service resolves only authorized
compatible inference/model-profile bindings. No default model, universal agent or
engine implementation, or project-specific development application is imposed by
the shared contract. This Epic retains its approved initial inference-adapter scope;
additional compatible adapters are not claimed delivered by this clarification.
When a later approved tool policy permits repository publication, trusted tool
infrastructure obtains scoped short-lived credentials automatically and keeps
provider keys/bootstraps outside model input. Session ownership and model choice
still grant no GitHub write, merge or deployment authority. Existing read/edit/test
defaults, unresolved hosting gates and one-active-run capacity remain unchanged.
