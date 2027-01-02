# Requirements

Describe what SlickFlow should do, its constraints and acceptance criteria here. GitHub issues track individual implementation work.

- [Roadmap](roadmap.md) — three goal Epics: main-release workflow-free control plane (#128, with workflow-free startup in #134 and live acceptance still separate), registration lifecycle (#129), then execution/next-step triggers (#130); owner review precedes stories for each Epic.
- [Staged review and feedback](review-and-feedback.md) — proposed QA, specialist-agent and human gates, a separate feedback store and governed skill improvement (#100).
- [Project-configured delivery](../user-guide/story-delivery.md) — reusable GitHub adapter with explicit repository/branch policy; SlickFlow supplies its native-parent, epic/story and human-review conventions (#181).
- [Main-only GitFlow and semantic versions](branching-and-versioning.md) — owner-directed default main/epic/story bases and explicit overrides (#133); main protection and human merge policy (#142); approved initial v0.1.0/main release identity and separate approval contract; broader release-staging and hotfix automation remains proposed (#100).
- [Roadmap consolidation record](../research/roadmap-reset-2026-11-26.md) — historical issue map; earlier Foundation/Planning/Execution and other trackers are superseded, not additional active Epics.

- [Single-worker protocol v1](worker-protocol.md) — proposed message and lease contract (#37), with implemented Boot-configured OAuth2 authentication boundary (#38).

- [Manual plan approval contract](../architecture/manual-plan-approval.md) — implemented single-pair approval/invalidation boundary (#46), without dispatch.

- [Initial control-plane deployment](control-plane-deployment.md) — target inventory and operating decisions (#108/#109), the read-only workflow inventory and preserving rollout decision (#137), and the Forgejo readiness, reviewed main publication and initialized-release authorization gates (#148, #139, #138), and live v0.1.0 acceptance (#140).

- [Deployable control-plane packaging](../user-guide/control-plane-packaging.md) — #110 artifact identity, ARM64 build and runtime/migration verification contract.

- [Control-plane hosting operations](../user-guide/control-plane-hosting.md) — #111 database/role bootstrap, migrator-owned schemas and runtime grants, recovery and required target evidence.

- [Control-plane CI and publication](../user-guide/control-plane-ci.md) — stable native check names for main protection and exact-main Forgejo publication with OpenBao publisher access, registry binding and digest/run provenance (#112, #135, #148). Read-only verification binds reviewed main integration and immutable native image pairs (#136).

The [control-plane deployment contract](control-plane-deployment.md#forgejo-deployment-authorization) defines independently pinned artifact and deployment-workflow revisions for preserving deployment.

- [Durable agent architecture](../architecture/durable-agent.md) — Epic [#178](https://github.com/skizzay/slickflow/issues/178), owner-authorized child stories with the independent #182 storage/#183 model foundations, #184 gated session API, #185 gated bounded dispatch, #186 guarded run controls, #187 authorized event history and streaming, #188 local artifacts and workspace recovery, and proposed tool execution; additional Epic without reprioritizing the three existing delivery goals.

- [Agent implementation plan](agent-implementation-plan.md) — #180–#194 order, native dependencies, epic/story branch bases, Development linkage, mandatory validation from frozen reviewed epic code and verified merge-driven issue closure for #178; [delivery guide](../user-guide/story-delivery.md).

- [Agent operating contract](agent-operating-contract.md) — #180 confirmed requirements, accepted development defaults and unresolved identity/model/hosting/tool decisions; affected capabilities remain unavailable until their gates are resolved.

- [Shared development/publication boundary](agent-operating-contract.md#shared-development-and-publication-boundary) — runtime-specific profile selection and trusted credential/tool authority; existing operating gates remain in force.
