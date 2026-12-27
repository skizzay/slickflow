# Developer authoring verification

Verification on 2026-12-27 for [task #175](https://github.com/skizzay/slickflow/issues/175).
The [operator guide](../user-guide/developer-authoring.md) is the canonical usage
contract; this page records observed evidence and its limits.

## Observed results

- Owner-local enrollment completed using a non-root OpenBao administrator session;
  the application retained no administrator token.
- A subsequent workstation invocation automatically authenticated through AppRole,
  accepted only the dedicated short-lived policy, read the exact Developer app
  record, and confirmed OpenBao self-revocation.
- App identity/installation checks succeeded. The GitHub installation token had
  Contents and Pull requests write access limited to `skizzay/slickflow`, with no
  administration/workflow scope. GitHub self-revocation was confirmed after use.
- On disposable issue-linked branches, the App authored signed commit
  [`7aef290`](https://github.com/skizzay/slickflow/commit/7aef290a0f4ec6beb3afe882b8b4ec99cb5825b5)
  and draft [PR #176](https://github.com/skizzay/slickflow/pull/176).
  GitHub reported author `slickflow-developer[bot]` and verified signature.
- The proposed owner-review rule shape was applied only to disposable `epic/175`:
  required owner review without bypass and administrator-only integration-branch
  updates. The App's attempt to advance that base was rejected with HTTP 422.
  Independent readback confirmed its head remained unchanged. No merge occurred.
- The PR was marked ready. Its App-originated Copilot request returned without a
  confirmed requested reviewer, so the tool reported failure rather than claiming
  review acceptance. An eligible owner-authorized review-request path is still
  needed when this occurs.
- PR #176 was closed, both disposable rulesets and both test branches were deleted,
  and the test-only local owner-rules snapshot was removed. The reusable AppRole
  bootstrap remains protected on the workstation.

## API constraints discovered

GitHub's native issue-linked branch mutation did not succeed with the App's
Contents/PR-only token. Branch creation/linkage remains in the trusted planning
setup path; the authoring tool operates on the resulting branch. No issue-write
permission was added to solve this.

GitHub hides bypass actor lists from callers without ruleset-write authority.
Rather than give authoring that privilege, the tool compares an owner-authenticated
private snapshot with live ruleset content and revision metadata. Equivalent
revision timestamps can use different time-zone offsets; comparison uses instants.
A changed or missing snapshot blocks mutation.

## Not established by this evidence

These tests do not activate the proposed rules on `main` or `epic/129`, merge the
implementation, enable workflow execution or establish automatic key/SecretID
rotation. Pending owner-authored PRs must integrate before mandatory independent
reviews are activated. A production-scope owner snapshot/readback and subsequent
app-authored story PR are still required for routine adoption. No secret value,
private endpoint, raw credential-bearing response or execution log is included.
