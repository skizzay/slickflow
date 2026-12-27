# Agent story delivery

Implements [#181](https://github.com/skizzay/slickflow/issues/181) for
[Epic #178](https://github.com/skizzay/slickflow/issues/178). The
[implementation plan](../requirements/agent-implementation-plan.md) owns story
order/dependencies; the [agent architecture](../architecture/durable-agent.md)
remains proposed until its implementation stories deliver.

## Read-only PR validation

The repository's `scripts/reconcile_agent_story.py` checks live GitHub metadata
through authenticated `gh api` calls to github.com. It never reads PR-body issue
references as authority. A valid story PR has all of the following:

- Head and base repositories are exactly skizzay/slickflow; base is `epic/178`.
- Head is `story/ISSUE`, with one matching native Development issue link.
- The issue has native parent #178 in this repository; the parent itself cannot
  be a story target. Foreign, missing and ambiguous links fail closed.
- Ready PRs have an accepted Copilot review request or a submitted Copilot review
  on the current head. Drafts defer this requirement. Truncated review inventories
  require inspection rather than a guessed result.

Replace PR_NUMBER with the implementation PR number. From the repository root:

```sh
python3 scripts/reconcile_agent_story.py PR_NUMBER
```

This invocation is read-only, including for merged or closed-unmerged PRs. It
prints bounded identity/status metadata, never prompts, credentials or raw API
errors. API failure, invalid metadata and missing review evidence return nonzero.
An accepted Copilot request is not a completed review or human approval; required
checks, resolved feedback and human merge authority remain separate gates.

The `Agent story delivery` workflow runs the isolated guard tests and this
validator for PRs targeting `epic/178`. Submitted, edited and dismissed reviews
also refresh validation so changed review evidence cannot rely on a stale check.
The job filters the exact repository and epic base for both event families and
checks out the event's PR head explicitly. It has read-only contents/issues/PR
permissions, no closure mode, no persistent checkout credentials and no deployment
secrets. It does not execute PR code with write credentials. The check must not be
described as a required branch-protection rule unless that setting is separately
configured and verified. A newly added workflow is not proof of a successful live
run; record its actual result in the implementation PR.

Native links can be established from the issue/PR Development sidebar or through
GitHub's manual closing-reference API. A branch link or prose reference alone is
not the required PR link. Creating a PR from an issue-linked branch may carry the
association forward; verify it. After adding/removing links, rerun validation if
GitHub did not emit an event that refreshes the check.

## Explicit merged-delivery reconciliation

GitHub does not close an issue from a closing keyword when a PR merges into a
nondefault branch. Closure here is an explicit operator command, not an automatic
privileged event workflow. See [GitHub linking behavior](https://docs.github.com/en/issues/tracking-your-work-with-issues/using-issues/linking-a-pull-request-to-an-issue).

Before invoking closure, verify delivered issue acceptance, tests, review evidence
and human merge authorization. Record the accepted PR head and the reviewed
pre-merge epic base commit. Do not derive acceptance from an agent assertion or
a merge event alone. The explicit invocation attests this delivery review; the
script cannot independently prove that an account's action was performed by a
human or that behavioral acceptance is correct.

Replace PR_NUMBER and both ACCEPTED identifiers with those reviewed values:

```sh
python3 scripts/reconcile_agent_story.py PR_NUMBER --close --accepted-head ACCEPTED_HEAD --accepted-base ACCEPTED_BASE
```

Only this explicit mode has a write operation. It repeats native linkage/review
validation and requires a non-draft MERGED PR, merge time, a non-bot user merger,
the accepted PR head, and a merge commit whose first parent is the accepted base.
Two-parent merges also require the accepted head as second parent. Squash merges
are supported. A moved epic tip does not invalidate the immutable merge-parent
check; rebased histories that do not preserve the reviewed base fail closed and
need separate manual investigation, not invented pins.

Immediately before mutation it reads and compares evidence again. A changed
association or review inventory stops closure. GitHub does not offer a single
atomic transaction across these reads and issue closure: this tool narrows that
window but does not claim an atomic remote compare-and-set. It PATCHes only the
matched child issue to completed and checks GitHub's response. The merged PR link
is retained. Exact retries see already-completed state and make no second write;
transport/response uncertainty is reconciled by rerunning with the same pins.
Issues closed for another reason are not rewritten.

Use an appropriately scoped operator identity for closure; read-only validation
does not need issue-write access. The script does not merge PRs, grant approval,
request reviewers, change branch protection or close the Epic. No long-lived
tokens belong in the repository, PR or evidence. Unknown/failed/unmerged results
leave the child open and require review.

## Bootstrap and activation limits

This story cannot validate itself through an already-installed epic workflow until
its changes are present. Its pre-merge evidence therefore includes local isolated
tests, a read-only live validation of its natively linked PR, and actual GitHub CI
results when available. After human-approved merge, reconcile #181 explicitly with
the same delivered-acceptance and commit-pin checks as every other story.

No automatic issue-closure service is activated by this change. The explicit
command is the delivered reconciliation path for nondefault-base merges, including
bootstrap. Operator verification remains required after each story merge. The
final Epic #178 follows its separate human-approved epic-to-main integration gate.

## Verification

The isolated Python suite exercises wrong/foreign targets, missing/ambiguous native
links, review requirements, exact acceptance pins, closed-unmerged PRs, changed
evidence, merge/squash delivery and idempotent closure. It executes the exact two
documented commands through the shared CLI with a fake GitHub boundary, without
network access or live mutations. The workflow's exact validator command is also
executed with a shell-injection fixture and read-only permission checks.
