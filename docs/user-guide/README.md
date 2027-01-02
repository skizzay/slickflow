# Consumer user guide

Instructions for people setting up and using SlickFlow belong here.

- [Agent artifacts and workspace recovery](agent-artifacts.md) — #188 managed local storage, checked snapshot restore and orphan cleanup.

- [Agent persistence foundation](agent-persistence.md) — isolated verification, independent agent schema and roles, atomic internal session storage and health-only startup (#182), plus artifact metadata (#188) and context snapshot provenance (#189). See the separate API and dispatch guides for gated operation.

- [Project-configured GitHub delivery](story-delivery.md) — reusable adapter arguments, SlickFlow's explicit repository/branch profile, advisory CI, frozen reviewed-source checks and human-approved reconciliation (#181).

Planned topics: installation, connecting a repository, approving work, following execution and reviewing results. Further setup instructions will be added as those capabilities become available.

- [Local control-plane bootstrap](local-control-plane.md) — migrate the database, start with an empty registry (#134), and check the local health endpoint. Includes prerequisites for optional legacy execution and configured signed-event dispatch.

- [GitHub webhook inbox](github-webhooks.md) — enable signed delivery ingestion and inspect processing status; includes the optional receipt-only hosting overlay, secret delivery and pending admin ingress gates (#114).

- [OAuth2 worker authentication](worker-authentication.md) — Spring Boot OAuth2 settings and principal mapping; job endpoints remain unimplemented.

- [Manual plan approval](manual-plan-approval.md) — configure one epic/story pair, issue approval/invalidation commands and understand internal parent preparation.

- [Deployment planning prerequisites](../requirements/control-plane-deployment.md) — dated two-host inventory, selected runtime budget, verified containment and remaining ingress/operating decisions; not an executable deployment runbook.

- [Control-plane packaging](control-plane-packaging.md) — matching non-root Java 21 runtime/migration images, immutable source identity and disposable PostgreSQL 18.6 smoke verification (#110).

- [Private control-plane hosting](control-plane-hosting.md) — dedicated shared-database roles and runtime grants, protected LDAP/OpenBao credentials, exact private registry pulls and preflight (#148), read-only workflow inventory (#137), bounded preserving transition (#138), live v0.1.0 acceptance (#140), separate runtime and migration hosts, and isolated recovery checks (#111).

- [Control-plane CI and publication](control-plane-ci.md) — native verification for main and Epic PRs, stable job check names, and main-only Forgejo publication with the OpenBao publisher exchange, private registry binding and digest/run provenance (#112, #135, #148). Read-only verification binds reviewed main integration and the current immutable native image pairs (#136).
- [SlickFlow main branch protection](main-branch-protection.md) — required PRs and native checks, prior or attested manual-merge owner approval, policy readback, and emergency restoration (#142).
- [Protected control-plane maintenance](protected-runner-probe.md) — protected probe/preserving-release dispatch, pre-Bash startup-hook removal, exact-main workflow enrollment, separate artifact/workflow pins, initialized-release authorization and failure reconciliation (#138).

- [Agent model profiles and inference](agent-model-profiles.md) — disabled-by-default registry, immutable deployment pins, scoped secret references, bounded HTTP and explicit qualification utility (#183).

- [Authenticated agent API](agent-api.md) — disabled-by-default JWT session/create/read/queued-run routes, static project/profile grants, durable replay and resource versions (#184), plus guarded pause, resume and cancel (#186).

- [Bounded agent turn dispatch](agent-dispatch.md) — shared PostgreSQL admission, lease fencing, opt-in llama.cpp text turns and uncertain outcome behavior (#185).

- [Agent event history and streaming](agent-api.md#committed-event-history-and-streaming) — #187 pagination, reconnect cursors, and retention-gap recovery.
