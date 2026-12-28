# Story PR delivery

Implemented under [#181](https://github.com/skizzay/slickflow/issues/181), this
tooling applies to story PRs targeting any `epic/NUMBER` branch in SlickFlow.
The native parent of the linked story determines the expected target epic.
Each epic's approved plan owns its story order and dependencies; the
[agent implementation plan](../requirements/agent-implementation-plan.md) is the
plan for #178. This shared validator does not grant epic approval or satisfy a
story dependency. Epic-to-main, release and hotfix PRs follow their separate
[branching rules](../requirements/branching-and-versioning.md).

## Trust boundary and source selection

The owner selected advisory CI with mandatory validation from reviewed epic code
before every merge and closure. The
[decision record](https://github.com/skizzay/slickflow/issues/181#issuecomment-8133222129)
records that conversation instruction. Candidate code, tests, workflow files and
green candidate checks are not an independent authorization boundary: a PR can
modify all of them. No required-check or default-branch bootstrap is activated.

The owner also selected human review as the approval authority:
[recorded instruction](https://github.com/skizzay/slickflow/issues/181#issuecomment-8133701778).
Copilot review is requested when a PR becomes ready, and its acceptance or
unavailability is reported, but its availability, completion or response does not
block validation, merge approval or accepted-delivery closure. The owner reviews
the actual diff, evidence and feedback and approves the exact head/base. Intent
to review is not approval, and neither an agent assertion nor CI output grants it.

An operator independently selects the full reviewed commit ID of the associated
`epic/NUMBER` branch from
trusted review records, verifies its identity against GitHub, fetches that object
and checks out a frozen copy in an operator-controlled directory. Do not use a
moving branch name, a revision supplied by candidate output, or an existing
candidate worktree. Untrusted execution must not have write access to this
checkout or its Git metadata. Verify its HEAD and clean state before use; a copied
candidate script with self-reported provenance is not trusted source.

After the reviewed object is available locally, replace TRUSTED_DIRECTORY with a
new operator-controlled path and REVIEWED_EPIC with the independently verified
full commit ID. Run this setup from the trusted repository checkout:

```sh
git worktree add --detach "TRUSTED_DIRECTORY" REVIEWED_EPIC
```

The operator must know that this revision contains the reviewed validator. If it
does not, stop and follow the explicit bootstrap procedure below. A clean worktree
or matching commit ID alone does not establish review or permission. Preserve the
frozen checkout for closure; do not automatically switch it to candidate code or
a newly merged tool revision. A tool update needs its own review before selection.

## Mandatory pre-merge operator validation

The repository's `scripts/reconcile_agent_story.py` checks live GitHub metadata
through authenticated `gh api` calls to github.com. It never reads PR-body issue
references as authority. A valid story PR has all of the following:

- Head and base repositories are exactly skizzay/slickflow; base is `epic/NUMBER`
  with a positive decimal issue number and no leading zeroes or extra suffix.
- One native Development issue link identifies the story. Its native parent is
  in this repository and matches the target epic number exactly.
- Head is `story/STORY` or `feature/EPIC-STORY`, with IDs matching that linked
  story and parent. The latter is the canonical feature form; the former is used
  by the owner-approved #178 plan. Naming does not authorize work outside a plan.
- A parent epic cannot be its own story target. Foreign, missing, mismatched and
  ambiguous links fail closed. The tool rejects main, hotfix and release targets.

Before merge, independently record the candidate head and current reviewed epic
base. Replace PR_NUMBER and both ACCEPTED identifiers with those exact values.
Use the frozen reviewed source, not the script in the PR workspace:

```sh
python3 "TRUSTED_DIRECTORY/scripts/reconcile_agent_story.py" PR_NUMBER --expected-head ACCEPTED_HEAD --expected-base ACCEPTED_BASE
```

This pinned invocation is read-only and requires an open, ready PR matching both
expected commits. A changed head/base, draft or closed PR fails. Record its result
and the independently selected source revision alongside the human merge approval.
Revalidate immediately before merge; any changed pin invalidates that approval.
The optional unpinned invocation used by CI emits only a metadata diagnostic. It
is not the required operator validation. None of these outputs can authenticate
the code that produced them; source trust comes from operator selection above.
The script prints bounded identity/status metadata, never prompts, credentials or raw API
errors. Core API failure or invalid delivery metadata returns nonzero. The tool
does not query Copilot requests or reviews, so unavailable or truncated Copilot
metadata cannot become an implicit gate. Human review, executed checks, feedback
disposition and exact-pin approval are mandatory operator responsibilities.

## Advisory CI

The `Story delivery advisory checks` workflow runs the isolated guard tests and
validator on PR changes targeting `epic/*`. The validator checks the full numeric
target and native parent relationship; the prefix filter alone grants no authority.
Copilot requests and outcomes are
reported separately; they do not trigger these delivery diagnostics.
The job filters the repository and epic prefix and
checks out the event's PR head explicitly. It has read-only contents/issues/PR
permissions, no closure mode, no persistent checkout credentials and no deployment
secrets. It does not execute PR code with write credentials. Its name, test result
and output can all be changed by the PR, so it must never substitute for the
operator validation or be presented as an independent merge gate. Installing a
required-check setting with the same name would not make its source trustworthy.
A bot-triggered review event may require maintainer authorization in GitHub; an
`action_required` run is not successful validation. Approval/retry must cover the
specific reviewed run and head, without weakening repository approval settings.
A newly added workflow is not proof of a successful live run; record actual results.

Native links can be established from the issue/PR Development sidebar or through
GitHub's manual closing-reference API. A branch link or prose reference alone is
not the required PR link. Creating a PR from an issue-linked branch may carry the
association forward; verify it. After adding/removing links, rerun validation if
GitHub did not emit an event that refreshes the check.

## Explicit merged-delivery reconciliation

GitHub does not close an issue from a closing keyword when a PR merges into a
nondefault branch. Closure here is an explicit operator command, not an automatic
privileged event workflow. See [GitHub linking behavior](https://docs.github.com/en/issues/tracking-your-work-with-issues/using-issues/linking-a-pull-request-to-an-issue).

Before invoking closure, verify delivered issue acceptance, tests, human review evidence
and human merge authorization. Record the accepted PR head and the reviewed
pre-merge epic base commit. Do not derive acceptance from an agent assertion or
a merge event alone. The explicit invocation attests this delivery review; the
script cannot independently prove that an account's action was performed by a
human or that behavioral acceptance is correct.

Use the same frozen reviewed validator source selected before merge. Replace
PR_NUMBER and both ACCEPTED identifiers with the reviewed delivery values:

```sh
python3 "TRUSTED_DIRECTORY/scripts/reconcile_agent_story.py" PR_NUMBER --close --accepted-head ACCEPTED_HEAD --accepted-base ACCEPTED_BASE
```

Only this explicit mode has a write operation. It repeats native identity
validation and requires a non-draft MERGED PR, merge time, a non-bot user merger,
the accepted PR head and a merge commit whose first parent is the accepted base.
The invocation attests human-reviewed delivery, acceptance and disposition of
feedback. A pending, stale, dismissed, completed or unavailable Copilot review
neither authorizes nor blocks closure. The tool cannot independently establish
that human review occurred; the operator must retain the actual approval evidence.
Two-parent merges also require the accepted head as second parent. Squash merges
are supported. A moved epic tip does not invalidate the immutable merge-parent
check; rebased histories that do not preserve the reviewed base fail closed and
need separate manual investigation, not invented pins.

Immediately before mutation it reads and compares evidence again. A changed
association or delivery metadata stops closure. GitHub does not offer a single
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

An epic must contain the validator and workflow in its own reviewed source before
the installed procedure is available there. General branch support does not
install or activate tooling on other epic branches. #181 supplies the initial
installation in #178; other epics inherit reviewed tooling through normal main
integration or separately approved propagation. No unrelated branch is modified
by this change.

When an epic's reviewed source lacks this validator, do not execute candidate code
and describe its result as trusted epic validation.
Bootstrap requires manual verification with the trusted GitHub interface/API:
inspect the exact repository/head/base pins, native Development PR link and parent,
reported Copilot request outcome, executed checks, feedback disposition
and delivered acceptance. Compare the candidate diff with the independently
reviewed epic base and review the validator itself. Record those facts and obtain
explicit human bootstrap approval for the exact installation head/base before merging.
This one-time manual source-installation review is not approval to skip future
operator checks or to change the epic-only branch flow.

After that approved merge, verify its parents and selected source identity, then
select the now-reviewed epic revision in a new frozen operator checkout. Perform
the installation story's closure through that reviewed source with accepted head/base pins. Subsequent
story merges and closures use the installed, independently reviewed epic code;
there is no recurring candidate self-validation exception.

No automatic issue-closure service is activated by this change. The explicit
command is the delivered reconciliation path for nondefault-base merges, including
bootstrap. Operator verification remains required after each story merge. The
final epic PR follows its separate human-approved epic-to-main integration gate.

## Verification

The isolated Python suite exercises wrong/foreign targets, missing/ambiguous native
links, non-blocking Copilot states, exact acceptance pins, closed-unmerged PRs, changed
evidence, expected pre-merge pins, merge/squash delivery and idempotent closure.
Fixtures cover multiple epics, both supported story branch forms, wrong parents,
malformed targets and rejection of non-story routes and parent-issue closure.
It executes all three documented commands in a disposable Git repository with a
fake GitHub boundary. A tampered candidate script is committed separately; the
frozen reviewed worktree still executes the original source for both validation
and closure. No network or live mutation is used. This tests source isolation,
not whether a human actually reviewed or approved a revision. The workflow's exact
diagnostic command is also executed with a shell-injection fixture and read-only
permission checks.
