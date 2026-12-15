# v0.1.0 live acceptance (#140)

Evidence for [#140](https://github.com/skizzay/slickflow/issues/140) under
[Epic #128](https://github.com/skizzay/slickflow/issues/128). This is a dated
acceptance record, not standing authority to repeat maintenance. The owner's
[acceptance summary](https://github.com/skizzay/slickflow/issues/140#issuecomment-7722805312)
records the controlled restart and delivery outcomes. Private policies, journals,
provider readbacks, fingerprints and credentials remain owner-controlled.

## Approved release and completed transition

Release [v0.1.0](https://github.com/skizzay/slickflow/releases/tag/v0.1.0) uses main
source/configuration `eb8a706038bb243d20d6931f33290e03a9ea2eaa`.
Its verified candidate SHA-256 is
`958c1a079419fa8039b61232008f1767fc63c7ad51ce61ee4563641df4646fe1`.
The protected workflow was enrolled at reviewed main revision
`bf6da6dfc1f46fa2ddf233e9aaa3489e994b3e0b`; its deployment workflow bytes match
the release revision. These are separate artifact and execution identities.

[Protected run 49323332862, attempt 2](https://github.com/skizzay/slickflow/actions/runs/49323332862/attempts/2)
succeeded. The bounded bootstrap removal reached the intended target state;
independent locked inspection matched the original preservation fingerprint.
That database worker ended with the runtime stopped and ingress closed. The
owner-authorized runtime activation and later receipt reopening were separate
supervised continuations, not consequences inferred from the Actions result.
The database transition was not repeated.

The live ARM64 runtime manifest is
`sha256:43794e070a7b7effbf8e0bef469f7e77261e172e3bc1c5c627cac1e6b9d62cf6`.
Independent readback confirmed this exact image/source and local HTTP health
200 / UP. Execution, approved-event inbox execution, manual approval and workers
remain explicitly disabled.

## Acceptance and corroboration

| Criterion | Evidence and scope |
|---|---|
| Empty workflow inventory | Read-only SQL independently confirmed zero domain registrations, engine definitions, runs, jobs and workflow source deliveries. |
| Controlled restart | Owner/operator acceptance records health UP and the same image/configuration and empty inventory after restart; this review did not repeat the restart. |
| Preservation | Locked transition inspection matched the pre-transition fingerprint; acceptance records prior inbox evidence surviving restart. Counts alone are not a content-preservation proof. |
| Signed ingress | Recorded signed synthetic request returned 202 and one receipt; invalid signature returned 401 and no receipt. SQL independently corroborated those stored/absent receipt outcomes. |
| Actual GitHub deliveries | Two new GitHub App issue deliveries were independently matched to PROCESSED inbox rows. Both repository associations were null; this proves receipt/classification, not registered-project association or execution. |
| Live public route | A fresh unsigned empty POST returned 401 rather than the earlier closed-route 503. That negative probe alone is not signed-delivery evidence. |
| No execution | Fresh SQL showed zero workflow runs, jobs and source deliveries; live command-line containment flags were disabled. |

The first runtime start was stopped by receipt cleanup. Corrected activation and
controlled restart returned healthy; ingress reopening and lease renewal are
recorded in operator acceptance. These failures were reconciled rather than
reported as uninterrupted success. Signed acceptance and actual deliveries
supply the positive ingress evidence; no new signed test was sent by this review.

## Limits and completion boundary

This establishes a live main-built control plane with no registered workflows
and working authenticated receipt/classification. It does not implement general
workflow registration/unregistration (#129), workflow triggering/advancement
(#130), worker activity or autonomous development/SRE execution.
Backup/restore remains deferred under #123; host reboot and broader credential
rotation/recovery are not claimed by this acceptance. The associated documentation
PR and owner final Epic acceptance remain completion gates; operational success
alone does not auto-close #128 or approve future maintenance.
