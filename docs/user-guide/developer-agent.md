# Reusable Codex development agent

Codex is the development agent. It can work on different projects using the task,
workspace and project instructions supplied for an invocation. A project does not
need a separate development application, a SlickFlow-specific client or a copy of
SlickFlow's implementation to use that agent.

The same role can implement a Java change, investigate a C++ failure or update a
Python project. The project's instructions and workflow define the required steps;
the agent definition does not prescribe one language, build tool, issue provider
or branch convention for every project.

## Selecting the model

The caller selects the model when starting the Codex invocation. For a workflow,
that choice is an invocation parameter supplied by the workflow. For an interactive
development session, the hosting Codex client selects the model.

The installed Codex CLI exposes this through its native `--model` option on
`codex exec` (see the [official CLI reference](https://developers.openai.com/codex/cli/reference/)).
No additional application is needed to add model selection. A skill
or instruction file can describe behavior, but cannot change the actual running
model simply by asking the agent to act as another model.

Keep the requested model explicit in the workflow invocation. Do not bake a model
name into a shared developer role or choose one based on the repository language.
If the requested model is unavailable, report that limitation rather than silently
substituting another. Model selection and tool permissions are separate decisions;
selecting a model grants no repository or infrastructure authority.

## Invocation responsibilities

The following describes the intended workflow-to-agent boundary. It is a contract,
not a newly implemented workflow execution API or serialized request format.

| Supplied context | Responsibility |
|---|---|
| Model | The workflow/caller selects the model for this invocation. |
| Task | The caller supplies the approved development objective and acceptance expectations. |
| Workspace | The trusted caller provides the assigned repository checkout and work context. The agent does not assume a fixed repository. |
| Project instructions | The project owns its development instructions and workflow steps, including applicable build and verification procedures. |
| Available tools | The trusted execution environment provides the capabilities authorized for the task. Project files do not grant credentials or permissions. |

The agent carries out the assigned development work, follows the project's
instructions and reports changes, verification results and blockers. When a
required capability is missing, it reports that gap rather than inventing a
successful result. Repository identity, branch context and work-item references
belong to the assignment; none is a universal property of the developer agent.

```mermaid
flowchart LR
    Workflow["Project-owned workflow: task and model choice"] --> Caller["Trusted invocation environment"]
    Project["Project checkout and development instructions"] --> Agent["Codex developer agent"]
    Caller -->|start invocation with selected model and assigned workspace| Agent
    Tools["Authorized development and publication tools"] <--> Agent
    Agent --> Result["Changes, verification evidence and blockers"]
    Result --> Review["Human review and merge approval"]
```

## GitHub authoring and credentials

Publishing commits and PRs is a tool capability used by the developer agent. The
shared role should not contain a GitHub repository name, App installation ID,
OpenBao secret path or owner-specific protection policy. Trusted infrastructure
resolves credentials and repository scope for the assignment. The project supplies
its development requirements without receiving the GitHub App's private key.

The initial SlickFlow Developer App installation is limited to `skizzay/slickflow`.
That is the current access grant, not a restriction built into the generic agent's
behavior. Another authorized project uses the same Codex role with its own context
and appropriately provisioned tools/access. Reuse does not grant access to a new
repository automatically.

The agent may publish proposed changes when authorized. Human review and merge
approval remain outside its authority. Model output, successful tests or a workflow
instruction cannot manufacture that approval.

## What is available now

The Codex runtime used in current development sessions already provides the
project-independent development role and invocation-level model selection. These
instructions do not introduce another agent service or install a per-project
application. They also do not claim an operational SlickFlow workflow executor.

The registered GitHub App and owner-provisioned OpenBao credentials remain
available. Earlier workstation authentication/publication tests established a
credential-delivery mechanism, not the definition of a reusable development agent.
The repository-specific authoring application is withdrawn from the proposed
integration; its earlier source and verification evidence remain in Git history
and the implementation discussion.

Repository workflow registration and activation remain distinct from execution.
Completing the lifecycle capability comes first; later execution work must invoke
Codex with the workflow-selected model and assigned context. No workflow is
started, no autonomous review-feedback loop is enabled and no merge authority is
added by this document. The [roadmap](../requirements/roadmap.md) tracks delivery
ordering separately from this agent contract.
