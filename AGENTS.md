# Agent instructions

SlickFlow is a public open-source orchestration project. Do not commit tokens, credentials, private source code, user data, or sensitive execution logs.

Architecture: Spring Boot orchestrator + PostgreSQL; Java polling worker; isolated Docker job containers; GitHub as issue/PR authority. Preserve separation of control and execution planes and a cloud-portable worker contract.

For every change: read relevant architecture and roadmap documents; link the GitHub issue; identify dependencies; implement the smallest coherent change; add/update tests; document verification and tradeoffs in the PR.

Aim to keep each story small: one observable, independently reviewable outcome with explicit dependencies and exclusions. Split independent scope before coding; keep atomic invariants and meaningful tests together. Code and documentation must match in the same PR.

Every example code snippet added to or changed in documentation must have a unit test that exercises the exact documented snippet or its shared tested source. This includes command, configuration and SQL examples, not just Java. A separately copied similar example, syntax/lint check or link check alone is insufficient. Keep tests isolated from production and secrets; supplement them with integration checks where needed.

Default branch flow: create an epic branch from reviewed `main`; create each story branch from the associated epic branch. Story PRs merge back into that epic branch, and the final epic PR merges back into `main`. Do not create a story branch from `main` or target a different base by habit. Explicit instructions may override these defaults for an edge case; record the instruction and actual source/target in the issue/PR. An override does not silently waive human approval, review or security constraints.

Link every story to its implementation branch in the GitHub issue’s Development section, not just in prose. Create new story branches through GitHub’s issue-linked branch mechanism from the approved epic commit, then verify the native association. For an existing branch that cannot be linked retroactively, link its implementation PR in Development and verify the PR’s head branch; report this fallback explicitly rather than recreating or deleting an active branch. Keep the link current when branches or PRs change.

When creating a PR, request a review from @copilot using GitHub’s reviewer-request mechanism. For draft PRs, request the review when marking them ready. Verify the request was accepted; if unavailable or rejected, report that explicitly. Copilot review does not replace required human approval.

Create child stories only after the owner has reviewed the corresponding Epic and agreed its scope. Never bypass human epic approval or final epic-to-main approval. Never auto-merge on an agent's assertion alone. Never treat a story dependency as satisfied until its PR has merged into the epic branch. Never expose Docker host socket to an untrusted development container. Escalate uncertain review feedback; cap remediation attempts.

Favor deterministic scheduling and state transitions over AI-generated control decisions. Design retries for idempotency and recovery.

Java conventions: use explicit imports for types instead of fully qualified class names in code, including tests; qualify a name only to resolve an actual collision. Use YAML for Spring configuration. Use Spring WebFlux for the HTTP layer; keep blocking JDBC/Flowable operations off reactive event-loop threads and preserve imperative transaction boundaries.
In the agent module, use Lombok for generated fields where applicable. Use `@Slf4j` for loggers. The module's Lombok configuration generates instance loggers.

Java tests: use JUnit 5 for new tests, with explicit Arrange, Act and Assert comment headings. Prefer MockitoExtension with annotated mocks and injection over manual mock creation. Keep framework-free unit tests distinct from disposable real-PostgreSQL integration tests; database guarantees require integration verification.

Documentation categories: [research](docs/research/README.md), [requirements](docs/requirements/README.md), [architecture](docs/architecture/README.md), and [consumer user guide](docs/user-guide/README.md). Read the [architecture overview](docs/architecture/overview.md) and [roadmap](docs/requirements/roadmap.md) before changes. Keep reproduction instructions beside spike code and link them from research.

Use hexagonal feature boundaries: keep domain and application code framework-free; expose use cases through inbound ports and persistence/provider/transaction needs through outbound ports. HTTP, scheduling, JDBC and serialization belong in adapters. Wire concrete implementations in configuration; adapters depend on core ports rather than one another. Preserve transaction semantics and architecture dependency tests when refactoring.

Before the first release, evolve the single V1 domain schema directly; do not maintain upgrade paths between development revisions. Architecture and user guides describe the current design, not a history of refactors.

## Where to read next

Start with the architecture overview and roadmap linked above, then the GitHub
issue's scope/dependencies and only the task-relevant guide below. Use that guide
to scope source inspection; a repository-wide scan is not the onboarding path.

| Task | Canonical guide |
|---|---|
| Java package layout, ports, adapters and wiring boundaries | [Hexagonal control plane](docs/architecture/hexagonal-control-plane.md) |
| PostgreSQL, workflow-free startup, retained registrations, bounded bootstrap removal and engine/domain transactions | [Control-plane persistence](docs/architecture/control-plane-persistence.md) |
| Webhook authentication, inbox and asynchronous processing | [Webhook inbox](docs/architecture/webhook-inbox.md) |
| Human plan approval, trusted pins and invalidation | [Manual plan approval](docs/architecture/manual-plan-approval.md) |
| Job/story/epic entities, transitions, approval and recovery guards | [Lifecycle](docs/architecture/lifecycle-states.md) |
| Main-only GitFlow branches, SemVer releases and hotfix propagation | [Branching and versioning](docs/requirements/branching-and-versioning.md) — proposed contract |
| QA, specialist-agent and human review; durable feedback and skill improvement | [Review and feedback](docs/requirements/review-and-feedback.md) — proposed contract |
| End-to-end target BPMN, review webhooks and matching Mermaid process views | [Development workflow reference](docs/architecture/workflow-reference.md) — non-executable architecture model |
| Reusable development performers, agent/inference/model selection and publication authority | [Workflow/provider boundaries](docs/architecture/workflow-boundaries.md#reusable-performers-and-model-selection) — agent implementations and inference backends are independently swappable |
| Flowable progression and ticket/repository integration boundaries | [Workflow and provider boundaries](docs/architecture/workflow-boundaries.md) — target design and implementation status |
| Spring Boot worker OAuth2 settings and principal mapping | [Worker authentication](docs/user-guide/worker-authentication.md) — external identity provider; authentication boundary only |
| Project-configured delivery validation and issue closure | [Project-configured delivery](docs/user-guide/story-delivery.md) — #181; advisory CI, frozen reviewed-epic validation and operator-attested reconciliation |
| Agent story order, dependencies and epic integration/issue closure | [Agent implementation plan](docs/requirements/agent-implementation-plan.md) — #178, child stories #180–#194 |
| Bounded agent turn dispatch, lease fencing and failure boundaries | [Agent dispatch](docs/user-guide/agent-dispatch.md) — #185; opt-in text turns |
| Agent owner decisions, development defaults and hosting/execution gates | [Agent operating contract](docs/requirements/agent-operating-contract.md) — #180; accepted development defaults; hosting choices remain gated |
| Agent foundation verification, schema/role isolation and health-only startup | [Agent persistence foundation](docs/user-guide/agent-persistence.md) — #182; trusted internal storage and schema verification |
| Authenticated agent session/queued-run API and static project/resource authority | [Agent API](docs/user-guide/agent-api.md) — #184; disabled by default until identity and grants are configured |
| Agent artifact promotion, orphan cleanup and workspace recovery | [Agent artifacts](docs/user-guide/agent-artifacts.md) — #188 managed local storage and snapshot verification |
| Agent event history, SSE reconnect and retention gaps | [Agent event API](docs/user-guide/agent-api.md#committed-event-history-and-streaming) — #187 |
| Trusted model registry, immutable profiles, bounded inference and qualification | [Agent model profiles](docs/user-guide/agent-model-profiles.md) — #183; disabled by default; fixtures are not live qualification |
| Durable agent sessions, llama.cpp profiles, remote API and recovery | [Durable remote agent](docs/architecture/durable-agent.md) — #182 storage foundation implemented; remote runtime proposed; Epic #178 has owner-authorized stories |
| Worker API messages, leases, fencing and cancellation | [Worker protocol](docs/requirements/worker-protocol.md) — proposed contract, not implemented endpoints |
| Initial deployment target, operating decisions and authorization gates | [Control-plane deployment contract](docs/requirements/control-plane-deployment.md) — proposed; host verification and owner decisions pending |
| Deployable runtime/migration images, revision identity and packaging smoke checks | [Control-plane packaging](docs/user-guide/control-plane-packaging.md) |
| Native CI checks, main-only Forgejo publication, OpenBao publisher access, release candidate verification and reruns | [Control-plane CI](docs/user-guide/control-plane-ci.md) |
| Main repository protection, reviewed integration evidence and emergency restoration | [Main branch protection](docs/user-guide/main-branch-protection.md) |
| Private registry pulls and preflight, host/database bootstrap, runtime secrets, read-only workflow inventory, restart and recovery | [Control-plane hosting](docs/user-guide/control-plane-hosting.md) |
| Protected probe, exact-main enrollment, initialized-release authorization and reconciliation | [Protected control-plane maintenance](docs/user-guide/protected-runner-probe.md) |
| Local build, verification and runtime commands | [Local control plane](docs/user-guide/local-control-plane.md) |
| Evidence behind a design decision or experiment reproduction | [Research index](docs/research/README.md) — historical evidence, not the current specification |

When a change adds or changes a feature contract, update its canonical guide and
category README in the same PR. Add/update this task map when a new reading path
is needed. Keep technical details in those guides rather than duplicating them
here; mark proposed behavior explicitly and keep current architecture/user guides
free of refactor history. Read further only when the task crosses a boundary or
the relevant guide points to a necessary decision.

## Documentation is part of done

For every change, assess documentation impact before coding and recheck it against
the final diff before marking the PR ready. This includes code/package structure,
behavior, contracts, configuration, build/run/test commands and operational limits.

- Update affected canonical requirements, architecture and consumer guides in the
  same PR as the change. Update research/reproduction instructions when evidence
  or experiments change. Do not defer necessary documentation to another agent.
- Keep agent discovery current: update affected category READMEs and AGENTS.md
  navigation when guides, entry points, package boundaries or file locations
  change. A new agent must be able to follow links to the relevant guide without
  scanning the repository. Keep detailed knowledge in one canonical guide.
- Document the current structure and behavior. Distinguish proposed, implemented
  and verified behavior; remove stale instructions. Update existing Mermaid
  diagrams when their flow changes, and add one when it materially clarifies a
  workflow or boundary. Preserve historical evidence in research, not as a
  running refactor history in current guides.
- Verify affected links, examples and commands as appropriate; parse changed
  Mermaid diagrams where tooling is available. Report unexecuted commands or
  unverified rendering explicitly. Keep sensitive data out of examples/evidence.
- In the PR, name the documentation updated and its verification. If no update is
  needed, state the specific reason after reviewing the relevant guides; a bare
  “docs not needed” is insufficient. Missing necessary documentation means the
  change is not complete and must not be marked ready for review.
