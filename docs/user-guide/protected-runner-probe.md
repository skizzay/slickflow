# Protected control-plane maintenance

The protected broker and fixed launcher originate in
[#113](https://github.com/skizzay/slickflow/issues/113).
[#138](https://github.com/skizzay/slickflow/issues/138) prepares the authorization
and reconciliation contract for the initialized service. The application checks
are fixture-tested. Production enrollment and the owner-authorized v0.1.0
preserving transition have [live acceptance evidence](../research/control-plane-live-acceptance-140.md).
Every subsequent operation still requires its own exact policy, current enrollment,
fresh locked readiness and owner authority.
GitHub requires the workflow on the default branch before offering dispatch.

## Workflow and fixed launcher

`.github/workflows/deploy-control-plane.yaml` accepts manual dispatch in this
repository on exact `refs/heads/main`. Its job requires environment
`control-plane-production` and runner labels `self-hosted`, `linux`, `x64`,
`slickflow-deploy`. Contents/Actions permissions are read-only; OIDC token issuance
is enabled for the approved job. There is no checkout, secret retrieval or
approval automation. Dispatch expressions enter environment variables, never
shell source. The shell invocation removes `BASH_ENV` and `ENV` before Bash
starts, and disables profile/rc startup files; clearing them in the script body
would be too late. Regression checks invoke this configured shell with synthetic
startup hooks and verify they cannot execute. The fixed commands are:

```text
/usr/local/bin/slickflow-deploy probe
/usr/local/bin/slickflow-deploy preserve --release RELEASE_ID
```

`action` defaults to `probe`, which rejects a release input. `preserve` requires
exactly 32 lowercase hexadecimal characters. The preserving command has a distinct broker path and cannot fall through to
legacy initial deployment. The release ID selects an independently
approved private controller policy; it cannot supply commands, paths, recipes,
credentials, resource overrides or mutable image tags. Invalid input exits before
the launcher is invoked. Concurrency shares the production maintenance group
and does not cancel an in-progress operation.

The administrator confirms a 40-minute deployment client budget, 45-minute
workflow timeout and 50-minute isolated VM/admission lifespan including boot and
cleanup. The backend has a 35-minute hard limit with bounded cleanup; probe keeps
its shorter client deadline. Queueing/running is not success: only verified
`complete` returns zero. Usage, busy, authorization/readiness denial, failure and
timeout have distinct nonzero launcher exits. A timeout or lost response requires
trusted status inspection, not blind resubmission or an implicit rollback.

## Enrollment and release approval

The administrator enrolls the reviewed
`.github/workflows/deploy-control-plane.yaml` path with exact repository and owner
IDs, `refs/heads/main`, protected environment and merged revision. Verify the
enrolled rule and GitHub workflow bytes after reviewed main integration. Use the
reviewed artifact source and independently approved current-main deployment
workflow revision as separate exact policy fields. An older approved main release
may use a later workflow revision only when the source is its ancestor and the
deployment workflow bytes are identical at both revisions and match the approved
workflow digest. Dispatch and installed enrollment bind the workflow revision;
publication and candidate checks bind the artifact revision. A changed main pin
requires policy review and exact enrollment again. Changed deployment workflow
bytes require a newly reviewed compatible release; they cannot be admitted by
this older-release path. Wildcards, PR heads, story
branches and Epic branches are ineligible. The earlier enrollment belongs to
the initial rollout and authorizes no #140 operation.

The existing broker selects a private version 3 policy using the opaque release
ID. It reads the exact policy pin, approval interval and revocation independently
from the request, plus the installed enrollment and an authenticated, owner-approved
dispatch bound to that release. It provides fresh host readback while holding both
maintenance locks. The [authorization validator](../../scripts/authorize_control_plane_deployment.py)
reruns the release verifier, confirms the current enrolled workflow and dispatch
against GitHub, and checks the exact versioned recipes and native immutable
references. The broker also verifies consumer pulls and previous registration,
configuration, compatibility and fencing. See the
[deployment authorization contract](../requirements/control-plane-deployment.md#forgejo-deployment-authorization).
Keep policy bytes, approval receipts, private runtime bindings and raw logs in
owner-controlled storage.

The selected service envelope is 1 CPU and 1 GiB each, with runtime heap 512 MiB.
Backup automation and verified recovery are owner-deferred under
[#123](https://github.com/skizzay/slickflow/issues/123) and must not block the
initial/ingress milestones or be reported as passed. The v3 policy records the owner deferral for this transition. Keep receipt
acceptance closed during maintenance. The target uses the reviewed receipt-only
configuration with execution, approved-event dispatch, manual approval and workers
disabled. Missing, stale, expired, revoked or inconsistent evidence blocks deployment.

The owner performs any secret-prompting enrollment in their private terminal;
no administrator credential belongs in chat or agent tools. Only after reviewed
workflow enrollment and release/readiness verification may the owner/application
agent dispatch. The owner personally approves the protected job; the trusted admin
then admits a fresh runner for that exact run, attempt and release. No agent may
approve or bypass that GitHub gate.

## Execution and acceptance boundary

The broker holds its database-then-Pi locks through authorization, ingress closure,
runtime fencing, state verification,
[bounded bootstrap removal](control-plane-hosting.md#preserving-transition-to-a-workflow-free-service)
and database preservation checks. The installed preserving worker ends at a verified
stopped target. Runtime activation/registration and receipt reopening require
explicit supervised continuations under the same maintenance controls; a successful
Actions database transition alone does not establish a healthy running service.
The v0.1.0 activation, restart and receipt acceptance are recorded separately.
Rotation shares these locks. Accepted operations remain supervised across runner loss. Failure leaves the
affected runtime stopped, ingress closed and fences retained for trusted
reconciliation. A durable operation record binds the approved policy and plan to
the original preservation fingerprint before removal. A fresh readback can
establish the original state or the matching target state. Hold mixed, unknown or
changed state for review. A matching target proceeds only with the compatible
workflow-free release. Jobs cannot recover fences, reset schemas or change approvals.

The protected probe succeeded in
[attempt 5](https://github.com/skizzay/slickflow/actions/runs/43960261892/attempts/5)
at the earlier enrolled revision `5ec4aeb122f5d14c1a737bbcae14148279adefd1`.
Its sanitized completion, no-private-IP/JWT-like public-log scan and runner
registration cleanup were independently checked. Admin reports backend/VM cleanup;
negative identity cases include unit coverage rather than every live wrong-claim
combination. This is probe acceptance, not application deployment.

The admin reports the deploy extension installed, tested with unit/disposable
fixtures and exercised for the completed initial release. Further operations need
a new approved policy; the initial release approval is closed. This workflow change is
verified by Actionlint and local input-routing tests:

```sh
python3 -m unittest discover -s scripts/tests -p test_deployment_workflow.py -v
```

The admin reports the corrected initial deployment completed in the supervised
backend at artifact revision `374b4d1bc3a5629f0bfe5065eee12ec64f5e8c5f`, with Pi
loopback health UP and ownership/runtime/default grants verified. GitHub run
`44942443475` attempt 1 was cancelled; do not describe it as a successful Actions
job. The backend completion was reconciled independently, and obsolete queued
attempt 3 was cancelled without admitting another runner. Initial-release approval
is closed; do not replay it against the now-initialized database.

Runner admission is manual per approved run and attempt. The
[receipt-only configuration](github-webhooks.md#hosted-receipt-only-configuration-114)
is active on the approved v0.1.0 runtime. Verified main publication (#139),
exact enrollment and owner-authorized preserving deployment/activation (#140)
have operational acceptance evidence. Controlled restart and positive/negative
signed delivery acceptance are recorded in the linked live acceptance record.
Record only sanitized revision and digest evidence, run identities, final
operation phase and acceptance results.
