# Requirements

Describe what SlickFlow should do, its constraints and acceptance criteria here. GitHub issues track individual implementation work.

- [Repository workflow lifecycle](workflow-lifecycle.md) — proposed v1 bundle, ownership, immutable versions, authorization, activation, retirement and API semantics; implementation status and delivery tracking are in the roadmap.

- [Roadmap](roadmap.md) — three goal Epics: delivered live workflow-free control plane with final Epic acceptance unconfirmed (#128), lifecycle contract and owner-authorized stories (#129), then execution/next-step triggers (#130) only after #129 closes.
- [Staged review and feedback](review-and-feedback.md) — proposed QA, specialist-agent and human gates, a separate feedback store and governed skill improvement (#100).
- [Main-only GitFlow and semantic versions](branching-and-versioning.md) — owner-directed default main/epic/story bases and explicit overrides (#133); main protection and human merge policy (#142); approved initial v0.1.0/main release identity and separate approval contract; broader release-staging and hotfix automation remains proposed (#100).
- [Roadmap consolidation record](../research/roadmap-reset-2026-11-26.md) — historical issue map; earlier Foundation/Planning/Execution and other trackers are superseded, not additional active Epics.

- [Single-worker protocol v1](worker-protocol.md) — proposed message and lease contract (#37), with implemented Boot-configured OAuth2 authentication boundary (#38).

- [Manual plan approval contract](../architecture/manual-plan-approval.md) — implemented single-pair approval/invalidation boundary (#46), without dispatch.

- [Initial control-plane deployment](control-plane-deployment.md) — target inventory and operating decisions (#108/#109), the read-only workflow inventory and preserving rollout decision (#137), and the Forgejo readiness, reviewed main publication and initialized-release authorization gates (#148, #139, #138), and live v0.1.0 acceptance (#140).

- [Deployable control-plane packaging](../user-guide/control-plane-packaging.md) — #110 artifact identity, ARM64 build and runtime/migration verification contract.

- [Control-plane hosting operations](../user-guide/control-plane-hosting.md) — #111 database/role bootstrap, migrator-owned schemas and runtime grants, recovery and required target evidence.

- [Control-plane CI and publication](../user-guide/control-plane-ci.md) — stable native check names for main protection and exact-main Forgejo publication with OpenBao publisher access, registry binding and digest/run provenance (#112, #135, #148). Read-only verification binds reviewed main integration and immutable native image pairs (#136).

The [control-plane deployment contract](control-plane-deployment.md#forgejo-deployment-authorization) defines independently pinned artifact and deployment-workflow revisions for preserving deployment.

- [Performer/model declaration boundary](workflow-lifecycle.md#performer-and-model-declarations) — static reusable activity inputs and agent/inference/model selection, independent of live runtime availability and execution.
