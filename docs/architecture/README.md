# Architecture

System structure, component boundaries, contracts and design decisions belong here.

- [Architecture overview](overview.md) — control/execution boundaries; default epic/story branches return to their bases, with explicitly instructed release-staging exceptions.

The intended stack is Java/Spring Boot with PostgreSQL and a separate Java worker controller. The [decision spike #18](https://github.com/skizzay/slickflow/issues/18) established bounded Flowable feasibility; the [live v0.1.0 control plane](../research/control-plane-live-acceptance-140.md)
has receipt/classification and empty-registry acceptance. End-to-end workflow
execution and worker integration remain outside that acceptance.

- [Flowable decision record](decisions/0002-flowable-spike-in-progress.md) — accepted bounded feasibility result; GitHub integration remains follow-up work.

- [Control-plane persistence bootstrap](control-plane-persistence.md) — workflow-free startup and retained history (#134), hosted workflow inventory (#137), bounded transactional bootstrap removal (#138), schema ownership, execution intent persistence, atomic approved startup (#89), indexed classified source-delivery claims/checkpoints (#103) and opt-in single-story inbox dispatch (#84), migration executable, run/approval uniqueness (#86) and WebFlux boundary for #7.

- [Verified webhook inbox](webhook-inbox.md) — HMAC ingress, metadata retention and asynchronous classification for #8; optional receipt-only hosting boundary for #114.

- [Hexagonal control-plane structure](hexagonal-control-plane.md) — framework-free core, ports, adapters and enforced dependency rules.

- [Separate job, story and epic lifecycle](lifecycle-states.md) — guarded transitions, internal approved-parent preparation (#88), injectable audit clock/command IDs, pinned identity and recovery boundaries for #14.

- [Worker OAuth2 authentication](../user-guide/worker-authentication.md) — Boot-managed JWT configuration and principal mapping; SlickFlow is a resource server, not an identity platform.
- [Worker protocol](../requirements/worker-protocol.md) — proposed API messages, lease ownership and cancellation/recovery diagrams; endpoints are not implemented yet.

- [Development workflow reference](workflow-reference.md) — proposed non-executable BPMN and matching actor-colored Mermaid views and Flowable IDE compatibility notes for epic coordination, normal releases, hotfix delivery, staged review and feedback-driven skill improvement (#100).

- [Flowable and provider boundaries](workflow-boundaries.md) — target event-driven orchestration, independent ticket/repository inputs, review/remediation/merge loop and worker boundaries; includes implementation-status distinctions. Approved workflow registration and startup are described in [control-plane persistence](control-plane-persistence.md).

- [Configured manual plan approval](manual-plan-approval.md) — human OAuth2 authority, immutable pins and transactional approval/invalidation (#46).

- [Deployment operating contract](../requirements/control-plane-deployment.md) — proposed two-host boundary, serialized maintenance and preservation requirements; remote PostgreSQL 18.6 (existing-service upgrade/recovery verified) and Pi Caddy behind Cloudflare Tunnel selected/proposed; application hosting is not provisioned.

- [Control-plane packaging](../user-guide/control-plane-packaging.md) — JRE-only runtime/migration image boundary and committed-source provenance (#110).

- [Private hosting and recovery](../user-guide/control-plane-hosting.md) — scoped DDL/DML identities, migrator-owned schemas and post-migration grants, remote persistence and restart/backup boundaries (#111).

- [Control-plane CI and publication](../user-guide/control-plane-ci.md) — native PostgreSQL/image verification, the independent source guard for main-only publication, the OpenBao publisher exchange, and shared Forgejo registry binding for release verification and hosting (#112, #135, #148).

- [Durable remote agent](durable-agent.md) — implemented independent agent-service storage foundation (#182), with [session/run state charts and transition events](durable-agent.md#session-and-run-state-charts); model-profile/inference foundations (#183) are disabled by default; authenticated metadata/submission API (#184) is gated; initial text turn dispatch (#185) is opt-in, with guarded controls and pre-inference recovery (#186). Ambiguous outcome recovery and tools remain proposed (#178); owner-authorized story breakdown is tracked in the [implementation plan](../requirements/agent-implementation-plan.md).

- [Agent operating contract](../requirements/agent-operating-contract.md) — #180 operating decisions and fail-closed gates for the proposed agent; development defaults accepted; hosting choices remain gated.

- [Reusable performers and model selection](workflow-boundaries.md#reusable-performers-and-model-selection) — project-owned development roles, independently swappable agent/inference adapters, model/profile resolution and trusted publication authority; workflow dispatch remains proposed.

- [Agent model profiles and inference](../user-guide/agent-model-profiles.md) — trusted YAML, immutable revision/manifest matching, bounded provider requests and opt-in qualification evidence (#183); no live model selected.

- [Authenticated agent API](../user-guide/agent-api.md) — OIDC/JWT settings, project/owner grants, atomic acceptance receipts, resource versions and off-event-loop persistence (#184); execution is dispatched asynchronously when enabled.

- [Agent artifacts and workspace recovery](../user-guide/agent-artifacts.md) — #188 storage and workspace invariants.

- [Agent committed events](../user-guide/agent-api.md#committed-event-history-and-streaming) — #187 durable sequence pagination, SSE, and gap handling.
