# Control-plane verification and publication

Native CI builds on [#112](https://github.com/skizzay/slickflow/issues/112),
with main-only publication under [#135](https://github.com/skizzay/slickflow/issues/135)
and the private Forgejo registry cutover under [#148](https://github.com/skizzay/slickflow/issues/148).
[Packaging](control-plane-packaging.md) owns image contents and local builds;
[hosting](control-plane-hosting.md) owns deployment inputs and maintenance.

## Source and permission boundary

`.github/workflows/control-plane.yaml` validates PRs targeting `main` or any
`epic/*` branch, including `epic/128`. It also validates main pushes and manual
dispatches. Each native amd64/ARM64 validation job
runs configuration/publication guard tests, the full Maven/PostgreSQL 18.6 suite,
paired image builds, packaged smoke checks and disposable hosting/recovery checks.
GitHub-hosted `ubuntu-24.04` and `ubuntu-24.04-arm` runners are used; no homelab
runner, deployment credential or database access is required. Native ARM64 runner
checks verify architecture execution, not Pi-specific capacity or networking.

The workflow is named `Control-plane artifacts`. Its exact native job check
names are `Verify (amd64)` and `Verify (arm64)`. These are the check identities
for [main branch protection](main-branch-protection.md), pinned to the GitHub
Actions app (`15368`).

PR validation has only `contents: read`, checkout credential persistence is off,
and no registry login occurs. The workflow does not use `pull_request_target`,
privileged PR approval paths or an artifact from untrusted code for publication.
Third-party actions are pinned to full commit SHAs; update pins explicitly.

Publication requires a push or manual dispatch in `skizzay/slickflow` on the exact
`refs/heads/main` ref and successful results from **both** native validation jobs.
A permissionless job makes case-sensitive comparisons of the event context before
the publication job can start. The publication script independently verifies
that context and the checked-out SHA before registry login and before any push.
Each native publication job targets the `control-plane-publication`
environment and rebuilds and smoke-tests its actual pair before the OpenBao
exchange. Only publication jobs have `id-token: write`. PR validation has
no publication environment, Forgejo credential or private access path.
Reviewed integration and main protection remain separate requirements for
production release eligibility. See the [release contract](../requirements/branching-and-versioning.md#goal-1-release-contract-133).

## Artifacts and provenance

Each trusted run publishes `slickflow-runtime` and `slickflow-migration` in the
same approved Forgejo namespace for both architectures once the administrator
enables credential delivery.

Discovery tags are `FULL_COMMIT-amd64` and `FULL_COMMIT-arm64`. Tags can move on
rerun: only `repository@sha256:DIGEST` references are deployment identities.
Images carry the full source revision and non-root UID/GID 10001. Pi runtime and
database-host migrator use different native image digests with the same revision.
There is no multi-platform manifest/index requirement for these split hosts.

The run summary and `control-plane-provenance-ARCH-ATTEMPT` workflow artifact
contain `provenance-ARCH.json` with the source revision, architecture, run URL,
attempt, approved registry binding hash and two role-specific manifest digests.
Keep the host and namespace in private configuration. GitHub retains distinct
archives per attempt for 30 days. Preserve the verified evidence independently
of that retention. The archives provide traceability and carry no signed
supply-chain attestation.

A failed test prevents publication jobs from starting. A publication failure can
leave an individual image pushed; it never emits a successful pair record before
both pushes/digest checks pass. Do not deploy from a failed/incomplete workflow
or combine architectures from different source revisions. Require full-run success
and both provenance records before selecting deployment artifacts. There is no
automatic image purge or rollback.

## Registry access and reruns

The administrator owns the approved network path, TLS, scoped Forgejo publisher
and read-only consumer identities, OpenBao custody and Forgejo PAT rotation.
Confirm private namespace visibility, capacity and retention before enabling
publication. Restrict the `control-plane-publication` environment to reviewed
main and require owner approval without bypass. The operator rotation
procedure is verified. Route and role readiness still require the approved
configuration review and negative checks. The GitHub publication environment is
configured with owner review, exact-main branch
admission, administrator bypass disabled and the approved binding pin; recheck
that policy before activation.

The administrator provisions two inputs only in that protected publication
environment:

| Input | Contents |
|---|---|
| Masked `SLICKFLOW_OPENBAO_CONFIG` | Noncredential connection metadata as compact JSON. Exact keys are `origin` (HTTPS DNS authority on standard port), `jwt_mount`, `role`, `kv_mount`, `publisher_path` within the KV v2 mount, `audience` and `policy`. |
| `SLICKFLOW_REGISTRY_BINDING_SHA256` | Independently approved `sha256:` digest of the exact lowercase registry DNS host, one slash and namespace, encoded as UTF-8 without a trailing newline. |

Keep the origin and route details private. The masked metadata supplies the
location and identity configuration for first contact. Publisher and reader
credentials belong in OpenBao, with no PAT or static OpenBao token supplied to
GitHub. The [publication adapter](../../scripts/get_openbao_publication_credentials.py)
rejects unexpected metadata fields and obtains the Actions JWT in memory. It
checks the exact repository and owner IDs, protected main ref, reviewed workflow
and SHA, event, and current run and attempt. The administrator binds the OpenBao
JWT role to the verified issuer, dedicated audience and approved claims for
that protected publication identity. Confirm the provider's actual subject
and claim representation at enrollment. The adapter's local claim comparison
checks consistency. OpenBao validates the JWT signature and bound claims.

Enroll the role to issue service tokens with an explicit maximum TTL of five
minutes. Set `token_ttl`, `token_max_ttl` and `token_explicit_max_ttl` to at most
five minutes, disable periodic tokens, and omit the default and identity
policies. Grant the dedicated policy read access to the exact publisher KV v2
data path and token self-revocation. Verify that the policy denies renewal
regardless of the API's renewable flag. Record role and policy readback before
enabling the route. The client contacts only the enrolled origin for JWT login,
publisher read and self-revocation. It uses hostname-verified HTTPS with
bounded responses and timeouts, and rejects redirects.
Keep the KV record to `registry`, `registry_binding_sha256`, `username`,
`token`, `scope` and `created_at`. The publisher requires an active KV version
and the single `write:package` scope for the dedicated organization.

After verifying the registry pin and confirming OpenBao self-revocation, the
adapter creates an owner-only mode 0600 handoff under the runner's temporary
directory. A failed or ambiguous exchange blocks publication. If OpenBao issued
a token but no revocation could be confirmed, its enrolled lease limits its
lifetime. The Forgejo PAT has a separate lifecycle. The publisher reads the PAT
through standard input to Docker and removes Docker's temporary configuration
on success or failure. The workflow removes the handoff in its always-run
cleanup step.

New publication targets only the approved Forgejo binding. Preserve historical
GHCR images, evidence and rollback access, including already deployed images.
Deletion, copying and retention changes require separate authorization. New
release selection requires Forgejo evidence on reviewed main.

Use the Actions run page to inspect checks and download both provenance records.
To repeat a known run without selecting an arbitrary source:

```sh
gh run rerun RUN_ID --repo skizzay/slickflow
gh run watch RUN_ID --repo skizzay/slickflow --exit-status
```

Manual dispatch can start validation on other selected refs. Only dispatch on
`refs/heads/main` is eligible for publication. GitHub requires the workflow on
the default branch before offering dispatch. Prior Epic-built artifacts remain
ineligible even if their commit later enters main.

### Forgejo PAT rotation

For the first Epic, [#148](https://github.com/skizzay/slickflow/issues/148)
requires a verified administrator-operated rotation procedure for the
publisher and both read-only consumer identities. Before accepting the story,
demonstrate a supported replacement for each identity with its exact package
scope. Update and read back the matching OpenBao record, then deliver and verify
the replacement through its intended publication or deployment path. Revoke
the predecessor and verify old-token rejection, accounting for the registry
bearer-token lifetime. Demonstrate recovery from interruption without losing
consumer access. Retain sanitized evidence.

The administrator verified the operator procedure. Keep the supporting
operational detail in the private administrator record. The owner temporarily
deferred automated Forgejo PAT rotation to
[#151](https://github.com/skizzay/slickflow/issues/151), outside the dependencies
of #148 and Epic #128. Automation design, cadence, server upgrades, broader
administrative authority and identity changes require separate approval. Database
and other credential-management requirements continue to apply.

## Verify a release candidate

[Story #136](https://github.com/skizzay/slickflow/issues/136) provides a read-only
[release candidate verifier](../../scripts/verify_release_candidate.py).
Run it from a trusted, reviewed checkout with Python 3, the GitHub CLI
authenticated to github.com with repository administration and Actions read
access, and Docker Buildx with the administrator-approved read-only session for
both private Forgejo packages. Supply the private binding through operator
configuration independent of the candidate.

| Input | Value |
|---|---|
| `--run-id` | GitHub Actions run ID for an exact-main push or manual dispatch after integration |
| `--source-revision` | Full lowercase Git SHA of the owner-merged source commit |
| `--configuration-revision` | Full lowercase Git SHA of the intended deployment configuration recorded by the owner |
| `--integration-receipt` | Owner-retained version 2 JSON receipt for the exact merge, checks, configuration and registry binding |
| `SLICKFLOW_REGISTRY` environment variable | Approved private host and namespace binding from operator configuration |
| `--trusted-receipt-digest` | SHA-256 pin in `sha256:` form independently obtained from the owner |

The verifier reconciles the [owner receipt](main-branch-protection.md#release-integration-receipt)
with GitHub's repository, merged PR, merge parents, main history, native PR checks
and live protection. It requires a same-repository PR integrated by the owner
using a two-parent merge commit. Squash and rebase integrations are outside this
path. The independently authenticated receipt can attest to separate prior
approval or owner review expressed through manual merge; the latter uses the
provider merge timestamp and requires explicit exact-head review attestation.
The selected approval method is retained in candidate integration evidence.
Historical native-run binding comes from the authenticated receipt, exact run
head/branch/event/attempt and required Actions check suite. The run API's live
PR associations can change when a branch is reused and are not historical proof.
Neither path waives historical/current protection, native checks or receipt-pin
authentication. The source checkout must match the verifier's reviewed workflow,
publication code, OpenBao adapter, registry binding implementation and
protection policy. The workflow and guard confirm the exact branch ref during publication. GitHub's
run API returns the short branch name.

Both native verify jobs and both native publish jobs must have succeeded in the
run's current attempt, along with the publication source job. The verifier
downloads the two provenance archives from GitHub by artifact ID, checks their
API digests and upload times, and compares their run, attempt, revision and
platform. It checks the private binding against the pinned owner receipt and
both provenance archives before resolving all four manifest digests in
[the registry](control-plane-packaging.md#release-candidate-images). The
archives supply only digests. The verifier constructs the exact references
from its own approved binding. It checks the current main and PR workflow
attempts again before emitting the record. Rerunning only failed jobs may keep
prior-attempt jobs and artifacts.
Rerun all jobs for one complete main attempt and verify again. A rerun of the
PR check workflow requires owner reconciliation of the pinned integration
evidence.

Success writes a version 2 JSON record with the binding hash and manifest
digests for release and [deployment approval](control-plane-hosting.md#release-candidate-evidence). An
unknown, expired, missing or inconsistent result exits with a nonzero status and
a diagnostic on standard error. Check provider read access and availability when
a read fails, or reconcile mismatches with the owner before retrying. Preserve
the receipt and selection evidence independently of GitHub's artifact retention.
The verifier makes no release or deployment changes. Positive live verification
requires an eligible main run following reviewed integration into main.
At deployment authorization, the [protected broker](protected-runner-probe.md#enrollment-and-release-approval)
pins the selected record and verifies the stable evidence again. A changed
current build or PR attempt, artifact, source, binding or integration evidence
invalidates the approval for that record.

## Verification and completion

Local tests exercise main-only eligibility, exact checkout, mock OpenBao
exchange and revocation, credential routing, partial pushes, digest-only
provenance, rejected registry evidence and redacted output. Run Actionlint
and observe both native story PR checks with publication skipped.

### Registry readiness and first main publication

Before merging #148 into the Epic, review the private route and OpenBao policy
configuration. Verify the authorized configuration and negative checks for
the narrow login, exact publisher-secret read and self-revocation routes.
Keep final workflow identity enrollment gated on the reviewed main revision.
Verify the registry target and prove an owner-authorized disposable push,
digest inspection and pull using the administrator's approved registry access.
Record private pull verification for both intended consumers. These checks use
the independent admin path and do not grant publication identity or private
access to a PR, story or Epic job.

After human-reviewed integration into protected main, confirm active branch
protection, reviewed source and exact workflow enrollment. Under
[#139](https://github.com/skizzay/slickflow/issues/139), observe the live
GitHub OIDC login, exact OpenBao publisher read and confirmed token
self-revocation for both native publication jobs. The protected run must publish both
matching image pairs and pass release candidate verification before selecting
the first release. A failed or ambiguous exchange leaves publication blocked.
The disposable registry evidence and the first main release have separate
approval requirements.

Receipt-only ingress configuration (#114) is also checked with
`./scripts/verify-hosting.sh --webhooks` on each native architecture before
publication, in addition to the disabled-webhook fixture. This exercises the
production overlay and synthetic HMAC receipt/classification with no dispatch;
it does not establish public TLS/rate limiting or live GitHub acceptance. See the
[webhook hosting contract](github-webhooks.md#hosted-receipt-only-configuration-114).
