# Workflow lifecycle boundary

Target architecture for [#129](https://github.com/skizzay/slickflow/issues/129),
specified by the [v1 lifecycle contract](../requirements/workflow-lifecycle.md).
This feature is proposed, not implemented by the documentation story #164.
The existing live service continues receipt/classification with execution disabled.

Lifecycle ports and repository bundle identities do not depend on an OS, CPU
architecture, container runtime or host filesystem layout. Java, Spring and
Flowable are control-plane implementation choices, not consumer prerequisites.
Host-specific runtime requirements remain in the
[operator hosting guide](../user-guide/control-plane-hosting.md). Future performer
platform constraints belong to execution capability contracts, not lifecycle
ownership or activation semantics.

## Project and control-plane boundary

This is the proposed #129 interaction boundary, not a report of deployed lifecycle
endpoints. The user project owns its definition and chooses when to request
registration or activation; SlickFlow owns authorization and durable lifecycle
state. The source-read credential and caller access credential are separate.

```mermaid
flowchart LR
    subgraph Project["User project — repository and authorized callers"]
        Author["Maintainer"]
        Repo["Git repository: pinned workflow bundle"]
        Client["Project CI or manual API client"]
        Author -->|commit definition| Repo
        Author -->|request lifecycle change| Client
    end
    Issuer["External identity issuer"]
    Operator["Platform operator"]
    subgraph SlickFlow["SlickFlow control plane — proposed #129"]
        API["Lifecycle HTTP API and authorization"]
        Source["Repository source adapter"]
        Validate["Bounded bundle validation"]
        State["Lifecycle domain and transaction"]
        Store[("PostgreSQL: versions, activation and engine definitions")]
        API --> Source
        Source --> Validate
        Validate --> State
        State --> Store
    end
    Client -->|obtain scoped access token| Issuer
    Client -->|authenticated lifecycle request| API
    Operator -->|enroll repository, trusted ref and grants| API
    Source -->|read exact commit using scoped source access| Repo
    API -->|identity, state or diagnostics| Client
```

The issuer grants access; repository contents never grant authority. Validation
alone creates no durable workflow registration. Registration retains an inert
version, and a separate activation request changes future-start eligibility.
Neither operation starts work. Hosting and project toolchains are outside this
boundary; SlickFlow's own repository uses the same consumer interface.

## Invocation paths and execution boundary

The solid path below describes today's receipt/classification service. Dashed
paths describe proposed lifecycle operations (#129) and later execution (#130).
They are separate invocations: a webhook is not a lifecycle registration request,
and activation is not a start command. Execution remains disabled today.

```mermaid
flowchart TD
    GitHub["GitHub event for a user project"] -->|signed webhook HTTP request| Receipt
    subgraph Control["SlickFlow control plane"]
        Receipt["Current: authenticate, persist and classify receipt"]
        Inbox[("Current durable webhook inbox")]
        Lifecycle["Proposed #129: lifecycle API"]
        Active[("Retained definitions and active selection")]
        Routing["Future #130: authorize and match start or continuation"]
        Instance["Future #130: independent instance pinned to version"]
        Receipt --> Inbox
        Lifecycle -.->|register and separately activate| Active
        Inbox -.->|future event processing| Routing
        Active -.->|eligible version for new start| Routing
        Routing -.->|new start selects version; continuation uses existing pin| Instance
    end
    Client["User project: authorized CI or manual lifecycle caller"] -.->|authenticated HTTP request| Lifecycle
    Manual["User project: authorized manual start caller"] -.->|future declared manual start| Routing
    Instance -.->|future work dispatch| Performer["Execution plane: authorized activity performer"]
    Performer -.->|future correlated result for pinned instance| Routing
```

#130 must define the exact manual-start/result interfaces and implement event
matching, authorization, idempotency and instance correlation. The arrows do not
specify runnable endpoints or imply that GitHub executes project workflow bundles.
New starts select the eligible version atomically; continuations retain their
instance's version even after activation changes. Multiple instances may share
one version. No #130 implementation is a prerequisite for #129 acceptance.

## Core and adapters

| Boundary | Responsibility |
|---|---|
| Framework-free lifecycle domain | Repository/workflow/version identity, immutable content/provenance, registered/active state, revision conflicts and retention invariants. |
| Application use cases/inbound ports | Authorize, validate, register, inspect, select/deactivate, retire/restore and replay a lifecycle request under a transaction. |
| Outbound repository source port | Read only the enrolled repository's exact commit/directory and corroborate trusted-ref provenance. GitHub API/token details stay in its adapter. |
| Outbound definition validator/compiler | Apply the supported bounded bundle/process/declaration grammar and produce inert engine content; no dynamic Java delegates or external resource resolution. |
| Outbound lifecycle/engine persistence ports | Retain versions, activation history and idempotent outcomes; share domain/Flowable transaction boundaries for registration. |
| Outbound access/transaction ports | Trusted principal grants, clock and imperative transaction behavior without Spring types in core code. |
| HTTP/security/configuration adapters | Authenticate/map external principals, WebFlux request/response handling, bounded parsing and wiring. Blocking source/JDBC/Flowable work stays off reactive event-loop threads. |

Lifecycle adapters depend on core ports rather than invoking each other. No
repository workflow imports internal SlickFlow application classes. Do not add
a generic provider/plugin framework or replace the existing control-plane stack.

## Persistence and consistency

Repository ownership, stable workflow identity, retained immutable versions and
activation history implement the first four responsibilities in the proposed
seven-table model. Exact physical tables are decided in the persistence story;
retain current evidence and compatibility rather than dropping legacy tables.
Development story/Epic/approval records are not mandatory workflow owners.

Register uses a transaction covering uniqueness checks, inert engine deployment,
version identity/content and the request outcome. A failure after engine work
rolls back both stores; concurrent duplicates produce one retained version and
one corresponding engine identity. Validate-only does not deploy engine content.
Repository fetching/parsing precedes mutation; the transaction consumes the exact
validated bytes and provenance, not a ref that is fetched again as latest.

Activation/retirement serialize the workflow's lifecycle revision and request
outcome in one transaction. A request cannot clear registration while another
request activates it from the same expected revision. Failed requests cannot
publish a partial selection. Activation history records prior/new version,
authority and time; recording history does not mutate version bytes.

Engine process keys must be scoped by the stable workflow/repository identity so
identical author-local process names from two repositories cannot collide. The
adapter retains any deterministic deployment transformation and its digest next
to the original bundle and exact engine definition ID. Never discover the selected
version by global process name or engine version counter.

No lifecycle endpoint starts an engine instance or schedules executable work.
Tests inspect engine/runtime/job state, not only mock invocation counts. Reject
constructs that execute or schedule effects during deployment. Worker availability
is irrelevant to registration/activation correctness.

## Future execution boundary

#130 consumes retained version IDs and activation state only after #129 is fully
accepted and closed. It owns atomic start-time selection, incoming-event effect
idempotency, independent invocation identities, pinned continuation routing and
performer execution. Its multiple instances can all reference one retained version.

Do not implement workflow-instance/event-application services, callback routers,
job leases or worker provisioning merely to test #129 retention. Use compatible
persistence fixtures or contract doubles to show unchanged immutable references.
The engine remains the authority for process position; application lifecycle
state is not a second workflow sequencer.

## Bootstrap and evidence boundaries

SlickFlow's own development workflow uses the same repository bundle and lifecycle
interface as the independent consumer. #129 documents/validates its static stages:
authorized work intake, isolated work, checks, PR publication, bounded feedback,
human review/merge wait and outcome/queue progression. These are declarations;
#130 supplies runtime implementations after #129 closure. No self-approval or
SlickFlow-only privileged start path is introduced.

A private operator record identifies the selected independent repository, current
access observations and missing source/identity prerequisites. Public docs contain
only generic adoption requirements; no private repository identity, tokens or
host details. #165 resolves onboarding capabilities early; #173 follows the guide
from that repository and records actual adoption separately from fixtures.
